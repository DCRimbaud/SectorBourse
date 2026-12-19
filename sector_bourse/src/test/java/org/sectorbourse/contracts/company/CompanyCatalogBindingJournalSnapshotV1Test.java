/*
 * 测试职责：验证兼容绑定始终按旧公司键排序，并允许多个旧语义行业映射到同一目录主体。
 * 边界：不持久化、不修改公司生命周期或交易主键。
 */
package org.sectorbourse.contracts.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CompanyCatalogBindingJournalSnapshotV1Test {
  @Test
  void deriveSortsConsortiumAliasesAndAllowsManyLegacyIdsToOnePortableId() {
    String profile = "company.hegemony.industry_group";
    CompanyCatalogEntryV1 entry =
        new CompanyCatalogEntryV1(
            CompanyPortableIdV1.derive("vanilla", "hegemony", "industry", profile),
            profile,
            "vanilla",
            "hegemony",
            "industry",
            "测试工业集团",
            "Test Industry Group",
            "HEG",
            "MANUAL",
            "PUBLIC");
    CompanyIdentityV1 defense = legacy("defense");
    CompanyIdentityV1 heavyIndustry = legacy("heavy_industry");
    CompanyIdentityV1 independent =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY,
            "hegemony",
            "heavy_industry",
            Optional.of("market-independent"),
            0L,
            "sxb.company.test.independent");

    CompanyCatalogBindingJournalSnapshotV1 bindings =
        CompanyCatalogBindingJournalSnapshotV1.derive(
            CompanyCatalogV1.of(Collections.singletonList(entry)),
            Arrays.asList(defense, heavyIndustry, independent));

    assertEquals(2, bindings.bindings().size());
    assertTrue(
        bindings
                .bindings()
                .get(0)
                .legacyCompanyId()
                .compareTo(bindings.bindings().get(1).legacyCompanyId())
            < 0);
    assertEquals(
        entry.companyId(),
        bindings.portableCompanyId(defense.companyId()).orElseThrow(AssertionError::new));
    assertEquals(
        entry.companyId(),
        bindings.portableCompanyId(heavyIndustry.companyId()).orElseThrow(AssertionError::new));
    assertFalse(bindings.portableCompanyId(independent.companyId()).isPresent());
  }

  @Test
  void conflictingLegacyBindingIsRejected() {
    String portableA =
        "company.v1.aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    String portableB =
        "company.v1.bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CompanyCatalogBindingJournalSnapshotV1(
                Arrays.asList(
                    new CompanyCatalogBindingV1("legacy-a", portableA),
                    new CompanyCatalogBindingV1("legacy-a", portableB))));
  }

  private static CompanyIdentityV1 legacy(String sector) {
    return new CompanyIdentityV1(
        CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
        "hegemony",
        sector,
        Optional.<String>empty(),
        0L,
        "sxb.company.test." + sector);
  }
}
