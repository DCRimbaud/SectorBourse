/*
 * 职责：验证公司候选投影端口的请求字段、编号列表解析和 fail-closed 行为。
 * 边界：使用内存协议夹具，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;

class StarsectorCompanyCatalogCandidateProjectionV1Test {
  @Test
  void serializesCatalogAndIdentityInputsWithoutComputingSelection() {
    CompanyCatalogEntryV1 entry =
        new CompanyCatalogEntryV1(
            "company.v1.test",
            "profile",
            "vanilla",
            "hegemony",
            "industry",
            "天工集团",
            "Tiangong Group",
            "TG",
            "MANUAL",
            "PUBLIC");
    CompanyIdentityV1 identity =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "heavy_industry",
            Optional.<String>empty(),
            0L,
            "sxb.company.test");
    String request =
        StarsectorCompanyCatalogCandidateProjectionV1.requestJson(
            CompanyCatalogV1.of(Collections.singletonList(entry)),
            Collections.singletonList(identity));

    assertTrue(request.contains("\"runtimeState\":\"PUBLIC\""));
    assertTrue(request.contains("\"aggregationKind\":\"FACTION_SECTOR_CONSORTIUM\""));
    assertTrue(request.contains("\"normalizedSector\":\"heavy_industry\""));
    assertEquals(64, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_COMPANY_CATALOG_CANDIDATES);
  }

  @Test
  void parsesOrderedUniqueIdsAndRejectsSemanticOrMalformedFailure() {
    List<String> ids =
        StarsectorCompanyCatalogCandidateProjectionV1.parseResponse(
            "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                + "\"companyIds\":[\"company-a\",\"company-b\"],\"diagnosticCode\":null}");
    assertEquals(2, ids.size());
    assertEquals("company-a", ids.get(0));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorCompanyCatalogCandidateProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"companyIds\":[],\"diagnosticCode\":\"SXB-CANDIDATE-REQUEST\"}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyCatalogCandidateProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                    + "\"companyIds\":[\"same\",\"same\"],\"diagnosticCode\":null}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorCompanyCatalogCandidateProjectionV1.parseResponse("{}"));
  }
}
