/*
 * 测试职责：验证旧公司身份只在可重算的目录身份上生成只读别名。
 * 失败不变量：独立市场公司不得误映射；篡改目录编号或类别必须拒绝。
 */
package org.sectorbourse.contracts.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CompanyCatalogAliasV1Test {
  private static final String PROFILE = "company.hegemony.mining_group";

  @Test
  void factionSectorCompanyResolvesToPortableCatalogIdentity() {
    CompanyCatalogEntryV1 entry = entry("hegemony", "resources", PROFILE, true);
    CompanyIdentityV1 legacy =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "mining",
            Optional.<String>empty(),
            3L,
            "sxb.company.equity.legacy");

    CompanyCatalogAliasV1 alias =
        CompanyCatalogAliasV1.resolve(legacy, CompanyCatalogV1.of(Collections.singletonList(entry)))
            .orElseThrow(AssertionError::new);

    assertEquals(legacy.companyId(), alias.legacyCompanyId());
    assertEquals(entry.companyId(), alias.portableCompanyId());
    assertEquals("HEG", alias.ticker());
    assertEquals("PUBLIC", alias.catalogRuntimeState());
  }

  @Test
  void independentMarketCompanyDoesNotBorrowFactionCatalogIdentity() {
    CompanyCatalogEntryV1 entry = entry("hegemony", "resources", PROFILE, true);
    CompanyIdentityV1 independent =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY,
            "hegemony",
            "mining",
            Optional.of("market-a"),
            0L,
            "sxb.company.equity.market");

    assertFalse(
        CompanyCatalogAliasV1.resolve(
                independent, CompanyCatalogV1.of(Collections.singletonList(entry)))
            .isPresent());
  }

  @Test
  void missingCatalogEntryFallsBackWithoutCreatingSyntheticAlias() {
    CompanyIdentityV1 legacy =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "mining",
            Optional.<String>empty(),
            0L,
            "sxb.company.equity.legacy");

    assertFalse(CompanyCatalogAliasV1.resolve(legacy, CompanyCatalogV1.empty()).isPresent());
  }

  @Test
  void catalogIdentityMustRecomputeBeforeAliasCanBeUsed() {
    CompanyCatalogEntryV1 forged = entry("hegemony", "resources", PROFILE, false);
    CompanyIdentityV1 legacy =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "mining",
            Optional.<String>empty(),
            0L,
            "sxb.company.equity.legacy");

    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompanyCatalogAliasV1.resolve(
                legacy, CompanyCatalogV1.of(Collections.singletonList(forged))));
  }

  @Test
  void portableIdentityRoundTripsThroughVerifiedLegacyAlias() {
    CompanyCatalogEntryV1 entry = entry("hegemony", "resources", PROFILE, true);
    CompanyCatalogV1 catalog = CompanyCatalogV1.of(Collections.singletonList(entry));
    CompanyIdentityV1 legacy =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "mining",
            Optional.<String>empty(),
            3L,
            "sxb.company.equity.legacy");

    CompanyIdentityV1 portable =
        CompanyCatalogAliasV1.portableIdentity(legacy, catalog).orElseThrow(AssertionError::new);

    assertEquals(CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY, portable.aggregationKind());
    assertEquals(entry.companyId(), portable.companyId());
    assertEquals(3L, portable.generation());
    assertEquals("sxb.company.equity.legacy", portable.displayNameKey());
    assertEquals(
        Optional.of(entry.companyId()), CompanyCatalogAliasV1.portableCompanyId(portable, catalog));
  }

  @Test
  void catalogBackedIdentityRejectsCatalogOriginDrift() {
    CompanyCatalogEntryV1 valid = entry("hegemony", "resources", PROFILE, true);
    CompanyIdentityV1 portable =
        CompanyIdentityV1.fromCatalog(
            new CompanyCatalogOriginV1("vanilla", "hegemony", "resources", PROFILE),
            "mining",
            0L,
            "sxb.company.equity.legacy");
    CompanyCatalogEntryV1 forged =
        new CompanyCatalogEntryV1(
            valid.companyId(),
            PROFILE + "_changed",
            valid.sourceModId(),
            valid.factionId(),
            valid.categoryId(),
            valid.chineseName(),
            valid.englishName(),
            valid.ticker(),
            valid.catalogSource(),
            valid.runtimeState());

    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompanyCatalogAliasV1.portableCompanyId(
                portable, CompanyCatalogV1.of(Collections.singletonList(forged))));
  }

  private static CompanyCatalogEntryV1 entry(
      String faction, String category, String profile, boolean recomputeIdentity) {
    String companyId =
        recomputeIdentity
            ? CompanyPortableIdV1.derive("vanilla", faction, category, profile)
            : "company.v1." + repeat('0', 64);
    return new CompanyCatalogEntryV1(
        companyId,
        profile,
        "vanilla",
        faction,
        category,
        "测试公司",
        "Test Company",
        "HEG",
        "MANUAL",
        "PUBLIC");
  }

  private static String repeat(char value, int count) {
    StringBuilder result = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
