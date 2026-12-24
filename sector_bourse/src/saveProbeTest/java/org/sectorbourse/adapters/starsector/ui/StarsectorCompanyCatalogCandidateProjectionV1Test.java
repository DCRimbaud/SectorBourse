/*
 * 职责：验证公司候选投影端口的 typed 请求字段、编号列表校验和 fail-closed 行为。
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
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp064ProjectCompanyCatalogCandidatesRequestV1T;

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
    SxbOp064ProjectCompanyCatalogCandidatesRequestV1T request =
        StarsectorCompanyCatalogCandidateProjectionV1.request(
            CompanyCatalogV1.of(Collections.singletonList(entry)),
            Collections.singletonList(identity));

    assertEquals("PUBLIC", request.getCatalogEntries()[0].getRuntimeState());
    assertEquals("FACTION_SECTOR_CONSORTIUM", request.getIdentities()[0].getAggregationKind());
    assertEquals("heavy_industry", request.getIdentities()[0].getNormalizedSector());
    assertEquals(64, LiveOperation.PROJECT_COMPANY_CATALOG_CANDIDATES);
  }

  @Test
  void parsesOrderedUniqueIdsAndRejectsSemanticOrMalformedFailure() {
    List<String> ids =
        StarsectorCompanyCatalogCandidateProjectionV1.validateIds(
            new String[] {"company-a", "company-b"});
    assertEquals(2, ids.size());
    assertEquals("company-a", ids.get(0));

    ResponseEnvelopeV1T invalid = new ResponseEnvelopeV1T();
    invalid.setStatus(LiveStatus.INVALID_INPUT);
    invalid.setDiagnosticCode("SXB-CANDIDATE-REQUEST");
    assertThrows(
        IllegalArgumentException.class,
        () -> LiveRuntimeTypedOperationV1.requireStatus(invalid, LiveStatus.PROJECTED));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCompanyCatalogCandidateProjectionV1.validateIds(
                new String[] {"same", "same"}));
    assertTrue(ids.contains("company-b"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorCompanyCatalogCandidateProjectionV1.validateIds(null));
  }
}
