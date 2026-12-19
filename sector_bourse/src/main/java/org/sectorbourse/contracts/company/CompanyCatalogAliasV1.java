/*
 * 职责：解析既有公司身份到可移植目录条目，并只在内存中派生 portable 身份值对象。
 * 边界：不修改账本主键、不创建挂牌状态、不写存档；独立市场公司不套用财团目录。
 * 失败语义：目录缺失返回 empty；目录编号重算或已目录化来源不一致时拒绝。
 */
package org.sectorbourse.contracts.company;

import java.util.Objects;
import java.util.Optional;

/** 旧公司身份与目录可移植身份的确定性解析器。 */
public final class CompanyCatalogAliasV1 {
  private final String legacyCompanyId;
  private final String portableCompanyId;
  private final String profileId;
  private final String sourceModId;
  private final String factionId;
  private final String categoryId;
  private final String ticker;
  private final String catalogRuntimeState;

  private CompanyCatalogAliasV1(CompanyIdentityV1 legacy, CompanyCatalogEntryV1 catalog) {
    this.legacyCompanyId = legacy.companyId();
    this.portableCompanyId = catalog.companyId();
    this.profileId = catalog.profileId();
    this.sourceModId = catalog.sourceModId();
    this.factionId = catalog.factionId();
    this.categoryId = catalog.categoryId();
    this.ticker = catalog.ticker();
    this.catalogRuntimeState = catalog.runtimeState();
    if (!legacy.factionId().equalsIgnoreCase(catalog.factionId())) {
      throw new IllegalArgumentException("legacy company and catalog faction disagree");
    }
    if (!CompanyCategoryResolverV1.resolve(legacy.normalizedSector())
        .equalsIgnoreCase(catalog.categoryId())) {
      throw new IllegalArgumentException("legacy company and catalog category disagree");
    }
    String derived =
        CompanyPortableIdV1.derive(
            catalog.sourceModId(), catalog.factionId(), catalog.categoryId(), catalog.profileId());
    if (!derived.equals(catalog.companyId())) {
      throw new IllegalArgumentException("catalog portable company id does not recompute");
    }
  }

  /**
   * 解析旧公司身份的目录别名。
   *
   * <p>只有势力财团可以映射；独立市场公司必须继续使用自己的市场绑定身份。
   */
  public static Optional<CompanyCatalogAliasV1> resolve(
      CompanyIdentityV1 legacy, CompanyCatalogV1 catalog) {
    Objects.requireNonNull(legacy, "legacy");
    Objects.requireNonNull(catalog, "catalog");
    if (legacy.aggregationKind() != CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM
        || legacy.independentMarketId().isPresent()) {
      return Optional.empty();
    }
    String category = CompanyCategoryResolverV1.resolve(legacy.normalizedSector());
    return catalog
        .findByFactionCategory(legacy.factionId(), category)
        .map(entry -> new CompanyCatalogAliasV1(legacy, entry));
  }

  /**
   * 返回旧公司或目录公司对应的可移植目录编号。
   *
   * <p>旧身份必须能通过目录别名解析；已目录化身份必须与当前目录条目逐字段一致，避免目录被修改后继续 复用旧快照中的伪造来源。
   */
  public static Optional<String> portableCompanyId(
      CompanyIdentityV1 identity, CompanyCatalogV1 catalog) {
    return portableIdentity(identity, catalog).map(CompanyIdentityV1::companyId);
  }

  /**
   * 返回把旧身份转换后的目录身份；已目录化身份通过校验后返回自身。
   *
   * <p>没有目录条目时返回空，不伪造跨机器编号；调用方决定保留旧身份还是显式排除。
   */
  public static Optional<CompanyIdentityV1> portableIdentity(
      CompanyIdentityV1 identity, CompanyCatalogV1 catalog) {
    Objects.requireNonNull(identity, "identity");
    Objects.requireNonNull(catalog, "catalog");
    if (identity.aggregationKind() == CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY) {
      return verifiedCatalogEntry(identity, catalog).map(ignored -> identity);
    }
    Optional<CompanyCatalogAliasV1> alias = resolve(identity, catalog);
    if (!alias.isPresent()) {
      return Optional.empty();
    }
    CompanyCatalogAliasV1 resolved = alias.get();
    return Optional.of(
        CompanyIdentityV1.fromCatalog(
            new CompanyCatalogOriginV1(
                resolved.sourceModId(),
                resolved.factionId(),
                resolved.categoryId(),
                resolved.profileId()),
            identity.normalizedSector(),
            identity.generation(),
            identity.displayNameKey()));
  }

  private static Optional<CompanyCatalogEntryV1> verifiedCatalogEntry(
      CompanyIdentityV1 identity, CompanyCatalogV1 catalog) {
    Optional<CompanyCatalogEntryV1> found = catalog.findByCompanyId(identity.companyId());
    if (!found.isPresent()) {
      return Optional.empty();
    }
    CompanyCatalogEntryV1 entry = found.get();
    CompanyCatalogOriginV1 origin = identity.catalogOrigin().get();
    if (!entry.sourceModId().equals(origin.sourceModId())
        || !entry.factionId().equals(origin.factionId())
        || !entry.categoryId().equals(origin.categoryId())
        || !entry.profileId().equals(origin.profileId())
        || !CompanyPortableIdV1.derive(
                entry.sourceModId(), entry.factionId(), entry.categoryId(), entry.profileId())
            .equals(entry.companyId())
        || !CompanyCategoryResolverV1.resolve(identity.normalizedSector())
            .equalsIgnoreCase(entry.categoryId())) {
      throw new IllegalArgumentException(
          "catalog-backed company identity disagrees with the loaded catalog entry");
    }
    return found;
  }

  public String legacyCompanyId() {
    return legacyCompanyId;
  }

  public String portableCompanyId() {
    return portableCompanyId;
  }

  public String profileId() {
    return profileId;
  }

  public String sourceModId() {
    return sourceModId;
  }

  public String factionId() {
    return factionId;
  }

  public String categoryId() {
    return categoryId;
  }

  public String ticker() {
    return ticker;
  }

  public String catalogRuntimeState() {
    return catalogRuntimeState;
  }
}
