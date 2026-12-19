/*
 * 测试职责：验证公司目录迁移预览只读、稳定，并明确区分四类映射结果。
 * 失败不变量：重复旧身份拒绝；独立市场不会被改号；缺失目录不被伪造成映射。
 */
package org.sectorbourse.contracts.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;

class CompanyCatalogMigrationPlanV1Test {
  @Test
  void previewOrdersItemsAndReportsAllFourOutcomes() {
    String profile = "company.hegemony.mining_group";
    CompanyCatalogEntryV1 entry =
        new CompanyCatalogEntryV1(
            CompanyPortableIdV1.derive("vanilla", "hegemony", "resources", profile),
            profile,
            "vanilla",
            "hegemony",
            "resources",
            "test",
            "Test",
            "HEG",
            "MANUAL",
            "PUBLIC");
    CompanyCatalogV1 catalog = CompanyCatalogV1.of(Collections.singletonList(entry));
    CompanyIdentityV1 mapped =
        identity(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "mining",
            Optional.<String>empty());
    CompanyIdentityV1 independent =
        identity(
            CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY,
            "hegemony",
            "mining",
            Optional.of("market-a"));
    CompanyIdentityV1 missing =
        identity(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "pirates",
            "mining",
            Optional.<String>empty());
    CompanyIdentityV1 alreadyCatalogBacked =
        CompanyIdentityV1.fromCatalog(
            new CompanyCatalogOriginV1("vanilla", "hegemony", "resources", profile),
            "mining",
            0L,
            "sxb.company.equity.migration-catalog-fixture");

    CompanyCatalogMigrationPlanV1 plan =
        CompanyCatalogMigrationPlanV1.preview(
            Arrays.asList(mapped, independent, alreadyCatalogBacked, missing), catalog);

    assertEquals(4, plan.items().size());
    assertTrue(plan.hasMissingCatalogEntry());
    assertTrue(
        plan.items().stream()
            .anyMatch(item -> item.status() == CompanyCatalogMigrationPlanV1.Status.MAPPED));
    CompanyCatalogMigrationPlanV1.ItemV1 mappedItem =
        plan.items().stream()
            .filter(item -> item.status() == CompanyCatalogMigrationPlanV1.Status.MAPPED)
            .findFirst()
            .get();
    assertTrue(mappedItem.remapsInstrument());
    assertEquals(
        EquityInstrumentIdentityV1.forCompanyId(mappedItem.legacyCompanyId()),
        mappedItem.legacyInstrumentId());
    assertEquals(
        EquityInstrumentIdentityV1.forCompanyId(entry.companyId()),
        mappedItem.targetInstrumentId());
    assertTrue(
        plan.items().stream()
            .anyMatch(
                item ->
                    item.status()
                        == CompanyCatalogMigrationPlanV1.Status.INDEPENDENT_MARKET_UNCHANGED));
    assertTrue(
        plan.items().stream()
            .anyMatch(
                item ->
                    item.status() == CompanyCatalogMigrationPlanV1.Status.ALREADY_CATALOG_BACKED));
    assertTrue(
        plan.items().stream()
            .anyMatch(
                item ->
                    item.status() == CompanyCatalogMigrationPlanV1.Status.CATALOG_ENTRY_MISSING));
    for (int index = 1; index < plan.items().size(); index++) {
      assertTrue(
          plan.items()
                  .get(index - 1)
                  .legacyCompanyId()
                  .compareTo(plan.items().get(index).legacyCompanyId())
              <= 0);
    }
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompanyCatalogMigrationPlanV1.preview(
                Arrays.asList(alreadyCatalogBacked, alreadyCatalogBacked), catalog));
  }

  private static CompanyIdentityV1 identity(
      CompanyAggregationKindV1 kind, String faction, String sector, Optional<String> market) {
    return new CompanyIdentityV1(
        kind, faction, sector, market, 0L, "sxb.company.equity.migration-fixture");
  }
}
