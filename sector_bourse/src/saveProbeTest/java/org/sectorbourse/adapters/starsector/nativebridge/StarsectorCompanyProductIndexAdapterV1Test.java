/*
 * 职责：验证 ABI90 生成请求、typed 替换体映射、策略复制和畸形响应拒绝。
 * 边界：只使用纯值公司状态与假 typed 响应，不加载 DLL 或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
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
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;
import org.sectorbourse.contracts.market.RatePpm;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp090PlanProductIndexDefinitionsRequestV1T;
import sxb.protocol.SxbOp090PlanProductIndexDefinitionsResultV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerComponentViewV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerIndexViewV1T;
import sxb.protocol.SxbProductIndexDefinitionPlannerReplacementBodyV1T;
import sxb.protocol.SxbProductIndexPolicyResultV1T;

class StarsectorCompanyProductIndexAdapterV1Test {
  @Test
  void encodesGeneratedPolicyAndCompanyLifecycleFacts() {
    SxbProductIndexPolicyResultV1T policy = policy(false, true, false, 3L, 7L, 0L);
    CompanyLifecycleStateV1 company = company();
    SxbOp090PlanProductIndexDefinitionsRequestV1T request =
        StarsectorCompanyProductIndexAdapterV1.encodeRequest(
            Collections.singletonList(company), policy);

    assertEquals(90, LiveOperation.PLAN_PRODUCT_INDEX_DEFINITIONS);
    assertEquals(false, request.getPolicy().getCompositeEnabled());
    assertTrue(request.getPolicy().getIndustryEnabled());
    assertEquals(3, request.getPolicy().getMinimumGroupComponents());
    assertEquals(7, request.getPolicy().getMaximumIndustryIndices());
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
        0, StarsectorCompanyProductIndexAdapterV1.parseResponse(success).getIndices().length);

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
            () -> StarsectorCompanyProductIndexAdapterV1.parseResponse(rejected));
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
        () -> StarsectorCompanyProductIndexAdapterV1.parseResponse(success));
  }

  @Test
  void emptyCompanyProjectionReturnsGeneratedEmptyIndexArray() {
    SxbProductIndexPolicyResultV1T policy = defaultPolicy();
    SxbProductIndexDefinitionPlannerReplacementBodyV1T expected =
        new SxbProductIndexDefinitionPlannerReplacementBodyV1T();
    expected.setIndices(new SxbProductIndexDefinitionPlannerIndexViewV1T[0]);
    StarsectorCompanyProductIndexAdapterV1 adapter =
        new StarsectorCompanyProductIndexAdapterV1(
            policy,
            (companies, observedPolicy) -> {
              assertEquals(Collections.emptyList(), companies);
              assertPolicy(policy, observedPolicy);
              return expected;
            });

    assertSame(expected, adapter.replacementBody(Collections.emptyList()));
    assertEquals(0, adapter.replacementBody(Collections.emptyList()).getIndices().length);
  }

  @Test
  void singleEligibleCompanyProducesCanonicalCompositeComponent() {
    CompanyLifecycleStateV1 state = company();
    String instrumentId = EquityInstrumentIdentityV1.forCompany(state.identity());
    SxbProductIndexDefinitionPlannerComponentViewV1T component =
        new SxbProductIndexDefinitionPlannerComponentViewV1T();
    component.setInstrumentId(instrumentId);
    component.setWeightPpm(1_000_000L);
    SxbProductIndexDefinitionPlannerIndexViewV1T index =
        new SxbProductIndexDefinitionPlannerIndexViewV1T();
    index.setIndexId("sxb-composite");
    index.setDisplayNameKey("sxb.index.composite");
    index.setKind("COMPOSITE");
    index.setComponents(new SxbProductIndexDefinitionPlannerComponentViewV1T[] {component});
    SxbProductIndexDefinitionPlannerReplacementBodyV1T expected =
        new SxbProductIndexDefinitionPlannerReplacementBodyV1T();
    expected.setIndices(new SxbProductIndexDefinitionPlannerIndexViewV1T[] {index});
    SxbProductIndexPolicyResultV1T policy = defaultPolicy();
    StarsectorCompanyProductIndexAdapterV1 adapter =
        new StarsectorCompanyProductIndexAdapterV1(
            policy,
            (companies, observedPolicy) -> {
              assertEquals(Collections.singletonList(state), companies);
              assertPolicy(policy, observedPolicy);
              return expected;
            });
    assertSame(expected, adapter.replacementBody(Collections.singletonList(state)));
    assertEquals(
        instrumentId,
        adapter
            .replacementBody(Collections.singletonList(state))
            .getIndices()[0]
            .getComponents()[0]
            .getInstrumentId());
  }

  private static SxbProductIndexPolicyResultV1T defaultPolicy() {
    return policy(true, true, true, 2L, 12L, 8L);
  }

  private static SxbProductIndexPolicyResultV1T policy(
      boolean compositeEnabled,
      boolean industryEnabled,
      boolean factionReadOnlyEnabled,
      long minimumGroupComponents,
      long maximumIndustryIndices,
      long maximumFactionIndices) {
    SxbProductIndexPolicyResultV1T policy = new SxbProductIndexPolicyResultV1T();
    policy.setCompositeEnabled(compositeEnabled);
    policy.setIndustryEnabled(industryEnabled);
    policy.setFactionReadOnlyEnabled(factionReadOnlyEnabled);
    policy.setMinimumGroupComponents(minimumGroupComponents);
    policy.setMaximumIndustryIndices(maximumIndustryIndices);
    policy.setMaximumFactionIndices(maximumFactionIndices);
    return policy;
  }

  private static void assertPolicy(
      SxbProductIndexPolicyResultV1T expected, SxbProductIndexPolicyResultV1T actual) {
    assertEquals(expected.getCompositeEnabled(), actual.getCompositeEnabled());
    assertEquals(expected.getIndustryEnabled(), actual.getIndustryEnabled());
    assertEquals(expected.getFactionReadOnlyEnabled(), actual.getFactionReadOnlyEnabled());
    assertEquals(expected.getMinimumGroupComponents(), actual.getMinimumGroupComponents());
    assertEquals(expected.getMaximumIndustryIndices(), actual.getMaximumIndustryIndices());
    assertEquals(expected.getMaximumFactionIndices(), actual.getMaximumFactionIndices());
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
