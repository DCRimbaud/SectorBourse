// 稳定的 NPC 公司身份值对象，规范公司 ID 由聚合形式、派系、规范化行业与可选独立市场哈希派生。
// 不变量：财团形式不得绑定独立市场，独立公司必须绑定市场身份；生成编号非负；展示键是资源键而非用户可见文本。
// 不可变且线程安全；withGeneration 在保持业务身份不变的前提下派生新代际身份。
// 构造失败语义：必需参数为空或格式非法时抛出异常，绝不产生带空哈希的半成品身份。
// 权威映射：fromAuthoritativeFields 原样保留 Rust 已校验的公司身份字段，不重复派生或闭包校验。
// 最近修改：2026-12-21。

package org.sectorbourse.contracts.company;

import java.util.Objects;
import java.util.Optional;

/**
 * 稳定的 NPC 公司身份。
 *
 * <p>规范的公司 ID 由聚合形式、派系、规范化行业以及 可选的独立市场身份派生。显示键和生成编号永远不会替代该身份。
 */
public final class CompanyIdentityV1 {
  private final String companyId;
  private final CompanyAggregationKindV1 aggregationKind;
  private final String factionId;
  private final String normalizedSector;
  private final Optional<String> independentMarketId;
  private final long generation;
  private final String displayNameKey;
  private final Optional<CompanyCatalogOriginV1> catalogOrigin;

  /**
   * 创建一个稳定的 NPC 公司身份。
   *
   * @param aggregationKind 聚合形式
   * @param factionId 稳定的派系身份
   * @param normalizedSector 规范化的行业身份
   * @param independentMarketId 可选的独立市场身份
   * @param generation 非负的公司生成编号
   * @param displayNameKey 稳定的资源键，绝不是用户可见文本
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果聚合形式与市场身份不一致
   */
  public CompanyIdentityV1(
      CompanyAggregationKindV1 aggregationKind,
      String factionId,
      String normalizedSector,
      Optional<String> independentMarketId,
      long generation,
      String displayNameKey) {
    this(
        aggregationKind,
        factionId,
        normalizedSector,
        independentMarketId,
        generation,
        displayNameKey,
        Optional.<CompanyCatalogOriginV1>empty(),
        null);
  }

  private CompanyIdentityV1(
      CompanyAggregationKindV1 aggregationKind,
      String factionId,
      String normalizedSector,
      Optional<String> independentMarketId,
      long generation,
      String displayNameKey,
      Optional<CompanyCatalogOriginV1> catalogOrigin,
      String explicitCompanyId) {
    this.aggregationKind = Objects.requireNonNull(aggregationKind, "aggregationKind");
    this.factionId = CompanyContractText.requireIdentifier(factionId, "factionId", 128);
    this.normalizedSector =
        CompanyContractText.requireIdentifier(normalizedSector, "normalizedSector", 128);
    this.independentMarketId = Objects.requireNonNull(independentMarketId, "independentMarketId");
    this.catalogOrigin = Objects.requireNonNull(catalogOrigin, "catalogOrigin");
    if (independentMarketId.isPresent()) {
      CompanyContractText.requireIdentifier(independentMarketId.get(), "independentMarketId", 128);
    }
    CompanyContractText.requireNonNegative(generation, "generation");
    this.generation = generation;
    this.displayNameKey =
        CompanyContractText.requireDisplayKey(displayNameKey, "displayNameKey", 192);
    if (aggregationKind == CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY) {
      if (!this.catalogOrigin.isPresent() || independentMarketId.isPresent()) {
        throw new IllegalArgumentException(
            "catalog portable company requires catalog origin and no independent market");
      }
      CompanyCatalogOriginV1 origin = this.catalogOrigin.get();
      if (!this.factionId.equals(origin.factionId())) {
        throw new IllegalArgumentException(
            "catalog portable company faction disagrees with origin");
      }
      if (!CompanyCategoryResolverV1.resolve(this.normalizedSector)
          .equalsIgnoreCase(origin.categoryId())) {
        throw new IllegalArgumentException(
            "catalog portable company sector disagrees with origin category");
      }
      this.companyId =
          explicitCompanyId == null
              ? CompanyPortableIdV1.derive(
                  origin.sourceModId(), origin.factionId(), origin.categoryId(), origin.profileId())
              : requireCanonicalCompanyId(explicitCompanyId, aggregationKind);
      return;
    }
    if (this.catalogOrigin.isPresent()) {
      throw new IllegalArgumentException("catalog origin requires catalog portable aggregation");
    }
    if (aggregationKind == CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM
        && independentMarketId.isPresent()) {
      throw new IllegalArgumentException("faction-sector consortium cannot bind one market");
    }
    if (aggregationKind == CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY
        && !independentMarketId.isPresent()) {
      throw new IllegalArgumentException("independent market company requires a market identity");
    }
    this.companyId =
        explicitCompanyId == null
            ? CompanyCanonicalHash.companyId(
                aggregationKind, this.factionId, this.normalizedSector, this.independentMarketId)
            : requireCanonicalCompanyId(explicitCompanyId, aggregationKind);
  }

  private CompanyIdentityV1(
      String companyId,
      CompanyAggregationKindV1 aggregationKind,
      String factionId,
      String normalizedSector,
      Optional<String> independentMarketId,
      long generation,
      String displayNameKey,
      Optional<CompanyCatalogOriginV1> catalogOrigin,
      boolean authoritative) {
    this.companyId = companyId;
    this.aggregationKind = aggregationKind;
    this.factionId = factionId;
    this.normalizedSector = normalizedSector;
    this.independentMarketId = independentMarketId;
    this.generation = generation;
    this.displayNameKey = displayNameKey;
    this.catalogOrigin = catalogOrigin;
  }

  /** 原样映射 Rust 已校验的公司身份字段，不重新派生 companyId 或执行身份闭包校验。 */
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
        catalogOrigin,
        true);
  }

  /** 从正式目录来源身份创建可移植目录公司身份。 */
  public static CompanyIdentityV1 fromCatalog(
      CompanyCatalogOriginV1 origin,
      String normalizedSector,
      long generation,
      String displayNameKey) {
    CompanyCatalogOriginV1 required = Objects.requireNonNull(origin, "origin");
    return new CompanyIdentityV1(
        CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY,
        required.factionId(),
        normalizedSector,
        Optional.<String>empty(),
        generation,
        displayNameKey,
        Optional.of(required),
        null);
  }

  /**
   * 使用已发布的规范字段重建公司身份，不重新计算 Rust 产出的公司编号。
   *
   * @param companyId Rust 产出的规范公司编号
   * @param aggregationKind 公司聚合形式
   * @param factionId 稳定势力标识
   * @param normalizedSector 规范化行业标识
   * @param independentMarketId 可选独立市场绑定
   * @param generation 非负公司代际
   * @param displayNameKey 稳定展示资源键
   * @param catalogOrigin 可选目录来源
   * @return 通过结构校验的不可变身份
   */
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
        Objects.requireNonNull(aggregationKind, "aggregationKind"),
        factionId,
        normalizedSector,
        Objects.requireNonNull(independentMarketId, "independentMarketId"),
        generation,
        displayNameKey,
        Objects.requireNonNull(catalogOrigin, "catalogOrigin"),
        Objects.requireNonNull(companyId, "companyId"));
  }

  /**
   * 返回规范的稳定公司身份。
   *
   * @return 规范的稳定公司身份
   */
  public String companyId() {
    return companyId;
  }

  /**
   * 返回聚合形式。
   *
   * @return 聚合形式
   */
  public CompanyAggregationKindV1 aggregationKind() {
    return aggregationKind;
  }

  /**
   * 返回稳定的派系身份。
   *
   * @return 稳定的派系身份
   */
  public String factionId() {
    return factionId;
  }

  /**
   * 返回规范化的行业身份。
   *
   * @return 规范化的行业身份
   */
  public String normalizedSector() {
    return normalizedSector;
  }

  /**
   * 返回可选的独立市场身份。
   *
   * @return 可选的独立市场身份
   */
  public Optional<String> independentMarketId() {
    return independentMarketId;
  }

  /**
   * 返回公司生成编号。
   *
   * @return 公司生成编号
   */
  public long generation() {
    return generation;
  }

  /**
   * 返回用于展示的稳定资源键。
   *
   * @return 用于展示的稳定资源键
   */
  public String displayNameKey() {
    return displayNameKey;
  }

  /** 返回目录可移植公司的派生来源；旧身份为空。 */
  public Optional<CompanyCatalogOriginV1> catalogOrigin() {
    return catalogOrigin;
  }

  /**
   * 返回在新生成编号下的相同业务身份。
   *
   * @param nextGeneration 新的非负生成编号
   * @return 具有所请求生成编号的不可变身份
   */
  public CompanyIdentityV1 withGeneration(long nextGeneration) {
    if (catalogOrigin.isPresent()) {
      return fromCatalog(catalogOrigin.get(), normalizedSector, nextGeneration, displayNameKey);
    }
    return new CompanyIdentityV1(
        aggregationKind,
        factionId,
        normalizedSector,
        independentMarketId,
        nextGeneration,
        displayNameKey);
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

  private static String requireCanonicalCompanyId(
      String value, CompanyAggregationKindV1 aggregationKind) {
    String pattern =
        aggregationKind == CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY
            ? "company\\.v1\\.[0-9a-f]{64}"
            : "[0-9a-f]{64}";
    if (!value.matches(pattern)) {
      throw new IllegalArgumentException(
          "companyId does not match the aggregation identity format");
    }
    return value;
  }
}
