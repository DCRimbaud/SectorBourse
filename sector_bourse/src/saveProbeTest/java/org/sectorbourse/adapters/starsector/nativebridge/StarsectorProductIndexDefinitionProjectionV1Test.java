/*
 * 职责：验证 ABI90 生成请求、typed 替换体映射和畸形响应拒绝。
 * 边界：只使用纯值公司状态与假 typed 响应，不加载 DLL 或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.modules.index.ProductIndexDefinitionPolicyV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp090PlanProductIndexDefinitionsRequestV1T;
import sxb.protocol.SxbOp090PlanProductIndexDefinitionsResultV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerComponentViewV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerIndexViewV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerReplacementBodyV1T;

class StarsectorProductIndexDefinitionProjectionV1Test {
  @Test
  void encodesGeneratedPolicyAndCompanyLifecycleFacts() {
    ProductIndexDefinitionPolicyV1 policy =
        new ProductIndexDefinitionPolicyV1(false, true, false, 3, 7, 0);
    CompanyLifecycleStateV1 company = company();
    SxbOp090PlanProductIndexDefinitionsRequestV1T request =
        StarsectorProductIndexDefinitionProjectionV1.encodeRequest(
            Collections.singletonList(company), policy);

    assertEquals(90, LiveOperation.PLAN_PRODUCT_INDEX_DEFINITIONS);
    assertEquals(false, request.getPolicy().getCompositeEnabled());
    assertTrue(request.getPolicy().getIndustryEnabled());
    assertEquals(3L, request.getPolicy().getMinimumGroupComponents());
    assertEquals(7L, request.getPolicy().getMaximumIndustryIndices());
    assertEquals(1, request.getCompanies().length);
    assertEquals(company.identity().companyId(), request.getCompanies()[0].getCompanyId());
    assertEquals("REFINING", request.getCompanies()[0].getNormalizedSector());
    assertEquals("hegemony", request.getCompanies()[0].getFactionId());
    assertTrue(request.getCompanies()[0].getListed());
    assertEquals("PRESENT", request.getCompanies()[0].getMarketExistence());
    assertEquals("ACTIVE", request.getCompanies()[0].getInstrumentLifecycle());
    assertEquals("VALID", request.getCompanies()[0].getObservationQuality());
    assertEquals(false, request.getCompanies()[0].getHasBlockers());
    assertEquals(100L, request.getCompanies()[0].getEconomicFlowProxy());
  }

  @Test
  void mapsTypedReplacementAndRejectsDiagnosticsOrInvalidWeights() {
    SxbProductIndexDefinitionPlannerReplacementBodyV1T body =
        new SxbProductIndexDefinitionPlannerReplacementBodyV1T();
    body.setIndices(new SxbProductIndexDefinitionPlannerIndexViewV1T[0]);
    SxbOp090PlanProductIndexDefinitionsResultV1T result =
        new SxbOp090PlanProductIndexDefinitionsResultV1T();
    result.setBody(body);
    ResponseEnvelopeV1T success =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PLAN_PRODUCT_INDEX_DEFINITIONS, LiveStatus.PLANNED, null, result);
    assertEquals(
        0, StarsectorProductIndexDefinitionProjectionV1.parseResponse(success).getIndices().length);

    ResponseEnvelopeV1T rejected =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PLAN_PRODUCT_INDEX_DEFINITIONS,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp090PlanProductIndexDefinitionsResultV1T());
    rejected.setDiagnosticCode("SXB-PRODUCT-INDEX-INPUT");
    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> StarsectorProductIndexDefinitionProjectionV1.parseResponse(rejected));
    assertEquals("SXB-PRODUCT-INDEX-INPUT", failure.getMessage());

    SxbProductIndexDefinitionPlannerComponentViewV1T component =
        new SxbProductIndexDefinitionPlannerComponentViewV1T();
    component.setInstrumentId("eq.x");
    component.setWeightPpm(0L);
    SxbProductIndexDefinitionPlannerIndexViewV1T index =
        new SxbProductIndexDefinitionPlannerIndexViewV1T();
    index.setIndexId("x");
    index.setDisplayNameKey("x");
    index.setKind("COMPOSITE");
    index.setComponents(new SxbProductIndexDefinitionPlannerComponentViewV1T[] {component});
    body.setIndices(new SxbProductIndexDefinitionPlannerIndexViewV1T[] {index});
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorProductIndexDefinitionProjectionV1.parseResponse(success));
  }

  private static CompanyLifecycleStateV1 company() {
    CompanyIdentityV1 identity =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY,
            "hegemony",
            "REFINING",
            Optional.of("jangala"),
            0L,
            "company.jangala");
    CompanyMarketObservationV1 observation =
        new CompanyMarketObservationV1(
            "jangala",
            "jangala:1",
            sha('a'),
            Optional.of("hegemony"),
            CompanyMarketOwnership.NPC,
            CompanyMarketVisibility.VISIBLE,
            "REFINING",
            true,
            RatePpm.ofUnitInterval(RatePpm.RATIO_DENOMINATOR),
            100L,
            100L,
            true,
            true,
            0L,
            false);
    return new CompanyLifecycleStateV1(
        identity,
        MarketExistence.PRESENT,
        ObservationQuality.VALID,
        HistoryMaturity.COLD_START,
        OwnershipReview.NONE,
        InstrumentLifecycle.ACTIVE,
        true,
        1L,
        1,
        1,
        0,
        0,
        1,
        0,
        1L,
        Optional.of(sha('b')),
        sha('c'),
        sha('d'),
        RatePpm.ofUnitInterval(RatePpm.RATIO_DENOMINATOR),
        100L,
        100L,
        Collections.singletonList("jangala"),
        Collections.singletonList(observation),
        Collections.<String>emptySet(),
        Collections.<org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1>emptySet(),
        sha('e'));
  }

  private static String sha(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
