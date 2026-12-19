/*
 * 职责：验证公司目录公开主体资格端口的 ABI75 请求、缓存和严格响应解析。
 * 边界：使用假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyPortableIdV1;

class StarsectorCompanyCatalogInstrumentEligibilityV1Test {
  private static final String PROFILE = "company.cfu.industry";
  private static final CompanyCatalogEntryV1 ENTRY = entry();

  @Test
  void serializesCatalogIdentityAndCachesRustGroupKey() {
    AtomicInteger calls = new AtomicInteger();
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorCompanyCatalogInstrumentEligibilityV1 eligibility =
        new StarsectorCompanyCatalogInstrumentEligibilityV1(
            CompanyCatalogV1.of(Arrays.asList(ENTRY)),
            request -> {
              calls.incrementAndGet();
              captured.set(request);
              return publicResponse("catalog:cfu|industry|" + ENTRY.companyId());
            });
    CompanyIdentityV1 identity = identity("CFU", "heavy_industry");

    Optional<String> first = eligibility.publicGroupKey(identity);
    Optional<String> second = eligibility.publicGroupKey(identity);

    assertEquals(first, second);
    assertEquals(Optional.of("catalog:cfu|industry|" + ENTRY.companyId()), first);
    assertEquals(1, calls.get());
    assertEquals(
        "{\"catalogEntries\":[{\"factionId\":\"CFU\",\"categoryId\":\"industry\","
            + "\"companyId\":\""
            + ENTRY.companyId()
            + "\"}],\"identity\":{\"companyId\":\""
            + identity.companyId()
            + "\",\"factionId\":\"CFU\",\"normalizedSector\":\"heavy_industry\"}}",
        captured.get());
    assertEquals(75, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_COMPANY_CATALOG_ELIGIBILITY);
  }

  @Test
  void absentCompanyIsCachedWithoutFallingBackToLegacyKey() {
    AtomicInteger calls = new AtomicInteger();
    StarsectorCompanyCatalogInstrumentEligibilityV1 eligibility =
        new StarsectorCompanyCatalogInstrumentEligibilityV1(
            CompanyCatalogV1.of(Arrays.asList(ENTRY)),
            request -> {
              calls.incrementAndGet();
              return absentResponse();
            });

    Optional<String> first = eligibility.publicGroupKey(identity("pirates", "defense"));
    Optional<String> second = eligibility.publicGroupKey(identity("pirates", "defense"));

    assertFalse(first.isPresent());
    assertFalse(second.isPresent());
    assertEquals(1, calls.get());
  }

  @Test
  void rejectsMalformedNonCanonicalAndContradictoryResponses() {
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorCompanyCatalogInstrumentEligibilityV1.parseResponse("{}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyCatalogInstrumentEligibilityV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PUBLIC\",\"groupKey\":\"legacy:a\","
                    + "\"diagnosticCode\":null,\"extra\":true}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyCatalogInstrumentEligibilityV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PUBLIC\",\"groupKey\":null,"
                    + "\"diagnosticCode\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyCatalogInstrumentEligibilityV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"ABSENT\",\"groupKey\":\"legacy:a\","
                    + "\"diagnosticCode\":null}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorCompanyCatalogInstrumentEligibilityV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"groupKey\":null,"
                    + "\"diagnosticCode\":\"SXB-CATALOG-ELIGIBILITY-IDENTITY\"}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyCatalogInstrumentEligibilityV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"groupKey\":\"legacy:a\","
                    + "\"diagnosticCode\":\"SXB-CATALOG-ELIGIBILITY-IDENTITY\"}"));
  }

  private static CompanyCatalogEntryV1 entry() {
    return new CompanyCatalogEntryV1(
        CompanyPortableIdV1.derive("kk", "CFU", "industry", PROFILE),
        PROFILE,
        "kk",
        "CFU",
        "industry",
        "天工集团",
        "Celestial Forge Group",
        "CFG",
        "MANUAL",
        "PUBLIC");
  }

  private static CompanyIdentityV1 identity(String faction, String sector) {
    return new CompanyIdentityV1(
        CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
        faction,
        sector,
        Optional.<String>empty(),
        0L,
        "sxb.company.equity.test-" + faction + "-" + sector);
  }

  private static String publicResponse(String groupKey) {
    return "{\"schemaVersion\":1,\"status\":\"PUBLIC\",\"groupKey\":\""
        + groupKey
        + "\",\"diagnosticCode\":null}";
  }

  private static String absentResponse() {
    return "{\"schemaVersion\":1,\"status\":\"ABSENT\",\"groupKey\":null,"
        + "\"diagnosticCode\":null}";
  }
}
