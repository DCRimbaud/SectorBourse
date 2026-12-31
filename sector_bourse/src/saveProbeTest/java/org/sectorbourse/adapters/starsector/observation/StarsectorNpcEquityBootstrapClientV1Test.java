/*
 * 测试职责：验证 ABI126 typed 请求编码、策略结果映射和闭合失败。
 * 边界：只使用确定性值对象与假 typed 响应，不加载 DLL、不启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKindV1;
import org.sectorbourse.contracts.economy.EconomyClassificationStatusV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.SxbEconomyCompanyProjectionBatchViewV1T;
import sxb.protocol.SxbEconomyCompanyProjectionPolicyViewV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanPlanViewV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanRequestV1KindV1;
import sxb.protocol.SxbNpcEquityBootstrapPlanSelectionViewV1T;
import sxb.protocol.SxbNpcEquityBootstrapPlanValuationPolicyViewV1T;
import sxb.protocol.SxbOp126PlanNpcEquityBootstrapRequestV1T;
import sxb.protocol.SxbOp126PlanNpcEquityBootstrapResultV1T;

class StarsectorNpcEquityBootstrapClientV1Test {
  private static final String HASH_D =
      "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";

  @Test
  void planEncodesGeneratedTypedFactsAndRejectsIncompleteResult() {
    AtomicReference<SxbOp126PlanNpcEquityBootstrapRequestV1T> captured =
        new AtomicReference<SxbOp126PlanNpcEquityBootstrapRequestV1T>();
    StarsectorNpcEquityBootstrapClientV1 client =
        new StarsectorNpcEquityBootstrapClientV1(
            request -> {
              captured.set(request);
              return GeneratedLiveOperationBindingsV1.response(
                  LiveOperation.PLAN_NPC_EQUITY_BOOTSTRAP,
                  LiveStatus.PLANNED,
                  null,
                  new SxbOp126PlanNpcEquityBootstrapResultV1T());
            });
    SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy = valuationPolicy();
    EconomyCompanyProjectionPolicyV1 projectionPolicy = testPolicy();

    assertThrows(
        IllegalStateException.class,
        () ->
            client.plan(
                classificationBatch(),
                projectionPolicy,
                CompanyCatalogV1.empty(),
                12L,
                valuationPolicy,
                Price.ofRaw(10_000L),
                campaignConfiguration(valuationPolicy)));

    SxbOp126PlanNpcEquityBootstrapRequestV1T request = captured.get();
    assertEquals(126, LiveOperation.PLAN_NPC_EQUITY_BOOTSTRAP);
    assertEquals(SxbNpcEquityBootstrapPlanRequestV1KindV1.Plan, request.getTag());
    assertEquals(
        400L,
        request
            .getClassifications()
            .getResults()[0]
            .getObservation()
            .getPermanentDamageMinorUnits());
    assertEquals(
        500L,
        request.getClassifications().getResults()[0].getObservation().getRestartCostMinorUnits());
    assertEquals(6_300_000_000L, request.getMinimumMarketCapCredits());
    assertEquals(20_000_000_000L, request.getMaximumMarketCapCredits());
    assertEquals(10_000L, request.getFallbackPriceRaw());
    assertTrue(request.getMultiInstrumentEnabled());
    assertEquals(4L, request.getMaximumInstrumentCount());
    assertEquals(100L, request.getLotSizeUnits());
    assertEquals(
        projectionPolicy.eligibleRoles().size(), request.getPolicy().getEligibleRoles().length);
    assertEquals(0, request.getMobileMarketIds().length);
  }

  @Test
  void planEncodesMobileMarketIsolationAndCommittedIncome() {
    AtomicReference<SxbOp126PlanNpcEquityBootstrapRequestV1T> captured =
        new AtomicReference<SxbOp126PlanNpcEquityBootstrapRequestV1T>();
    StarsectorNpcEquityBootstrapClientV1 client =
        new StarsectorNpcEquityBootstrapClientV1(
            request -> {
              captured.set(request);
              return GeneratedLiveOperationBindingsV1.response(
                  LiveOperation.PLAN_NPC_EQUITY_BOOTSTRAP,
                  LiveStatus.PLANNED,
                  null,
                  new SxbOp126PlanNpcEquityBootstrapResultV1T());
            });
    SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy = valuationPolicy();
    Map<String, Long> adjustments = new LinkedHashMap<String, Long>();
    adjustments.put("company-a", Long.valueOf(350L));

    assertThrows(
        IllegalStateException.class,
        () ->
            client.plan(
                classificationBatch(),
                testPolicy(),
                CompanyCatalogV1.empty(),
                12L,
                valuationPolicy,
                Price.ofRaw(10_000L),
                campaignConfiguration(valuationPolicy),
                adjustments,
                Arrays.asList("mobile-b", "mobile-a")));

    SxbOp126PlanNpcEquityBootstrapRequestV1T request = captured.get();
    assertEquals(
        Arrays.asList("mobile-a", "mobile-b"), Arrays.asList(request.getMobileMarketIds()));
    assertEquals(1, request.getMobileIncomeAdjustments().length);
    assertEquals("company-a", request.getMobileIncomeAdjustments()[0].getCompanyId());
    assertEquals(350L, request.getMobileIncomeAdjustments()[0].getExtraIncomeMinorUnits());
  }

  @Test
  void planReturnsProjectionBatchFromSingleAbi126Response() {
    EconomySectorClassificationBatchV1 classifications = classificationBatch();
    EconomyCompanyProjectionPolicyV1 projectionPolicy = testPolicy();
    SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy = valuationPolicy();
    SxbEconomyCompanyProjectionPolicyViewV1T policyView =
        new SxbEconomyCompanyProjectionPolicyViewV1T();
    policyView.setPolicyVersion(projectionPolicy.policyVersion());
    policyView.setEligibleRoles(
        projectionPolicy.eligibleRoles().stream().map(Enum::name).toArray(String[]::new));
    policyView.setEligibleKinds(
        projectionPolicy.eligibleKinds().stream().map(Enum::name).toArray(String[]::new));
    policyView.setAllowPlayerOwned(projectionPolicy.allowPlayerOwned());
    policyView.setAllowNonFunctional(projectionPolicy.allowNonFunctional());
    policyView.setAllowBuilding(projectionPolicy.allowBuilding());
    policyView.setAllowUpgrading(projectionPolicy.allowUpgrading());
    policyView.setPolicyHash(projectionPolicy.policyHash());
    SxbEconomyCompanyProjectionBatchViewV1T batch = new SxbEconomyCompanyProjectionBatchViewV1T();
    batch.setInputClassificationHash(classifications.classificationHash());
    batch.setInputClassificationCount(classifications.results().size());
    batch.setPolicy(policyView);
    batch.setCompanies(new sxb.protocol.SxbEconomyCompanyProjectionProjectionViewV1T[0]);
    batch.setExclusions(new sxb.protocol.SxbEconomyCompanyProjectionExclusionViewV1T[0]);
    batch.setProjectionBatchHash(HASH_D);
    SxbNpcEquityBootstrapPlanPlanViewV1T planView = new SxbNpcEquityBootstrapPlanPlanViewV1T();
    planView.setSelections(new SxbNpcEquityBootstrapPlanSelectionViewV1T[0]);
    planView.setPlanHash(HASH_D);
    SxbOp126PlanNpcEquityBootstrapResultV1T result = new SxbOp126PlanNpcEquityBootstrapResultV1T();
    result.setLifecyclePolicy(lifecyclePolicy());
    result.setValuationPolicy(valuationPolicy);
    result.setBootstrapMarkets(new SxbNpcEquityBootstrapPlanSelectionViewV1T[0]);
    result.setPlan(planView);
    result.setProjectionBatch(batch);
    StarsectorNpcEquityBootstrapClientV1 client =
        new StarsectorNpcEquityBootstrapClientV1(
            request ->
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.PLAN_NPC_EQUITY_BOOTSTRAP, LiveStatus.PLANNED, null, result));

    StarsectorNpcEquityBootstrapClientV1.PlanResultV1 decoded =
        client.plan(
            classifications,
            projectionPolicy,
            CompanyCatalogV1.empty(),
            12L,
            valuationPolicy,
            Price.ofRaw(10_000L),
            campaignConfiguration(valuationPolicy));

    assertEquals(HASH_D, decoded.projectionBatch().projectionBatchHash());
    assertEquals(1, decoded.projectionBatch().inputClassificationCount());
    assertTrue(decoded.plan().selections().isEmpty());
  }

  @Test
  void fallbackEncodesZeroMarketsAndRejectsIncompleteResult() {
    AtomicReference<SxbOp126PlanNpcEquityBootstrapRequestV1T> captured =
        new AtomicReference<SxbOp126PlanNpcEquityBootstrapRequestV1T>();
    StarsectorNpcEquityBootstrapClientV1 client =
        new StarsectorNpcEquityBootstrapClientV1(
            request -> {
              captured.set(request);
              return GeneratedLiveOperationBindingsV1.response(
                  LiveOperation.PLAN_NPC_EQUITY_BOOTSTRAP,
                  LiveStatus.FALLBACK_PLANNED,
                  null,
                  new SxbOp126PlanNpcEquityBootstrapResultV1T());
            });
    GameEconomySnapshot economy =
        new GameEconomySnapshot(
            new GameRuntimeIdentity(
                "0.98a", "cycle 1", "player", "hegemony", "seed-a", "normal", false),
            1,
            1,
            0,
            0,
            0,
            0,
            0,
            Collections.emptyList(),
            1,
            1,
            0,
            Collections.emptyList(),
            Collections.emptyList(),
            EconomySectorClassificationBatchV1.fromAuthoritativeFields(
                Collections.emptyList(), HASH_D, HASH_D),
            Collections.<String, Integer>emptyMap(),
            Collections.singletonList("mobile-market"));

    assertThrows(
        IllegalStateException.class,
        () ->
            client.fallback(
                economy, CompanyCatalogV1.empty(), 12L, Price.ofRaw(10_000L), 10_000_000L, 100L));

    assertEquals(SxbNpcEquityBootstrapPlanRequestV1KindV1.Fallback, captured.get().getTag());
    assertEquals(0, captured.get().getMarkets().length);
    assertEquals(12L, captured.get().getListingGameDay());
    assertEquals(10_000L, captured.get().getFallbackPriceRaw());
    assertEquals(10_000_000L, captured.get().getSharesOutstandingUnits());
    assertEquals(100L, captured.get().getLotSizeUnits());
    assertEquals(
        Collections.singletonList("mobile-market"),
        Arrays.asList(captured.get().getMobileMarketIds()));
  }

  @Test
  void valuationPolicyReturnsTypedRustPolicyAndRejectsMalformedPayload() {
    SxbNpcEquityBootstrapPlanValuationPolicyViewV1T policy =
        new SxbNpcEquityBootstrapPlanValuationPolicyViewV1T();
    policy.setPolicyVersion("npc-equity-market-cap-anchor-v5");
    policy.setMinimumMarketCapCredits(6_300_000_000L);
    policy.setMaximumMarketCapCredits(20_000_000_000L);
    policy.setPolicyHash("16eb9382872dba5b63da60a93d698ba829caffab660f34bfa4dde410fe162f5d");
    SxbOp126PlanNpcEquityBootstrapResultV1T result = new SxbOp126PlanNpcEquityBootstrapResultV1T();
    result.setValuationPolicy(policy);
    result.setBootstrapMarkets(new SxbNpcEquityBootstrapPlanSelectionViewV1T[0]);
    StarsectorNpcEquityBootstrapClientV1 client =
        new StarsectorNpcEquityBootstrapClientV1(
            request -> {
              assertEquals(
                  SxbNpcEquityBootstrapPlanRequestV1KindV1.ValuationPolicy, request.getTag());
              assertEquals(6_300_000_000L, request.getMinimumMarketCapCredits());
              assertEquals(20_000_000_000L, request.getMaximumMarketCapCredits());
              return GeneratedLiveOperationBindingsV1.response(
                  LiveOperation.PLAN_NPC_EQUITY_BOOTSTRAP,
                  LiveStatus.VALUATION_POLICY_READY,
                  null,
                  result);
            });

    SxbNpcEquityBootstrapPlanValuationPolicyViewV1T decoded =
        client.valuationPolicy(6_300_000_000L, 20_000_000_000L);

    assertEquals("npc-equity-market-cap-anchor-v5", decoded.getPolicyVersion());
    assertEquals(policy.getPolicyHash(), decoded.getPolicyHash());
    assertFalse(decoded.getMinimumMarketCapCredits() <= 0L);

    SxbOp126PlanNpcEquityBootstrapResultV1T closed = result;
    closed.setValuationPolicy(null);
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorNpcEquityBootstrapClientV1.decodeValuationPolicyResponse(
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.PLAN_NPC_EQUITY_BOOTSTRAP,
                    LiveStatus.VALUATION_POLICY_READY,
                    null,
                    closed)));
  }

  @Test
  void lifecyclePolicyReturnsGeneratedTypedRustPolicyAndRejectsMalformedPayload() {
    SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T policy = lifecyclePolicy();
    SxbOp126PlanNpcEquityBootstrapResultV1T result = new SxbOp126PlanNpcEquityBootstrapResultV1T();
    result.setLifecyclePolicy(policy);
    result.setBootstrapMarkets(new SxbNpcEquityBootstrapPlanSelectionViewV1T[0]);
    StarsectorNpcEquityBootstrapClientV1 client =
        new StarsectorNpcEquityBootstrapClientV1(
            request -> {
              assertEquals(
                  SxbNpcEquityBootstrapPlanRequestV1KindV1.LifecyclePolicy, request.getTag());
              return GeneratedLiveOperationBindingsV1.response(
                  LiveOperation.PLAN_NPC_EQUITY_BOOTSTRAP,
                  LiveStatus.LIFECYCLE_POLICY_READY,
                  null,
                  result);
            });

    SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T decoded = client.lifecyclePolicy();

    assertNotSame(policy, decoded);
    assertEquals(1L, decoded.getSchemaVersion());
    assertEquals(1L, decoded.getCanonicalEncodingVersion());
    assertEquals("npc-equity-lifecycle-v1", decoded.getPolicyVersion());
    assertEquals(2L, decoded.getCompanyListingMinCompleteScans());
    assertTrue(decoded.getIndependentMarketSplitEnabled());
    assertEquals(12L, decoded.getDelistReviewConsecutiveCompleteScans());
    assertEquals(HASH_D, decoded.getPolicyHash());

    result.setLifecyclePolicy(null);
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorNpcEquityBootstrapClientV1.decodeLifecyclePolicyResponse(
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.PLAN_NPC_EQUITY_BOOTSTRAP,
                    LiveStatus.LIFECYCLE_POLICY_READY,
                    null,
                    result)));
  }

  private static EconomySectorClassificationBatchV1 classificationBatch() {
    EconomyIndustryObservationV1 observation =
        EconomyIndustryObservationV1.fromAuthoritativeFields(
            "market-a",
            "hegemony",
            "hegemony",
            "heavy_industry",
            "heavy_industry",
            Optional.of("heavy_industry"),
            OptionalLong.empty(),
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            OptionalLong.of(3_600_000_000L),
            OptionalLong.of(1_200_000_000L),
            OptionalLong.of(60_000L),
            OptionalLong.of(400L),
            OptionalLong.of(500L),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            HASH_D);
    EconomySectorClassificationV1 classification =
        EconomySectorClassificationV1.fromAuthoritativeFields(
            observation,
            EconomyClassificationStatusV1.CLASSIFIED,
            Optional.of(
                EconomySectorDefinitionV1.fromAuthoritativeFields(
                    "heavy_industry", EconomySectorRoleV1.MANUFACTURING, HASH_D)),
            Optional.of("rule-heavy_industry"),
            Collections.singletonList("rule-heavy_industry"),
            EconomyAggregationKeyV1.fromCanonicalFields(
                EconomyAggregationKindV1.FACTION_SECTOR,
                "hegemony",
                "hegemony",
                "heavy_industry",
                HASH_D),
            HASH_D);
    return EconomySectorClassificationBatchV1.fromAuthoritativeFields(
        Collections.singletonList(classification), HASH_D, HASH_D);
  }

  private static CampaignStartConfigurationV1 campaignConfiguration(
      SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy) {
    return CampaignStartConfigurationV1.fromRustValidated(
        1,
        100L,
        10_000_000L,
        Price.ofRaw(10_000L),
        true,
        4,
        testPolicy(),
        valuationPolicy.getPolicyVersion(),
        valuationPolicy.getMinimumMarketCapCredits(),
        valuationPolicy.getMaximumMarketCapCredits(),
        valuationPolicy.getPolicyHash(),
        HASH_D,
        new byte[] {1, 0, 0, 0});
  }

  private static SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy() {
    SxbNpcEquityBootstrapPlanValuationPolicyViewV1T policy =
        new SxbNpcEquityBootstrapPlanValuationPolicyViewV1T();
    policy.setPolicyVersion("npc-equity-market-cap-anchor-v5");
    policy.setMinimumMarketCapCredits(6_300_000_000L);
    policy.setMaximumMarketCapCredits(20_000_000_000L);
    policy.setPolicyHash("16eb9382872dba5b63da60a93d698ba829caffab660f34bfa4dde410fe162f5d");
    return policy;
  }

  private static EconomyCompanyProjectionPolicyV1 testPolicy() {
    return new EconomyCompanyProjectionPolicyV1(
        "npc-equity-operating-company-v2",
        EnumSet.of(
            EconomySectorRoleV1.PRODUCTIVE,
            EconomySectorRoleV1.PROCESSING,
            EconomySectorRoleV1.MANUFACTURING,
            EconomySectorRoleV1.LOGISTICS,
            EconomySectorRoleV1.SERVICES,
            EconomySectorRoleV1.RESEARCH,
            EconomySectorRoleV1.FINANCE),
        EnumSet.of(EconomyIndustryKindV1.INDUSTRY),
        true,
        false,
        false,
        false,
        HASH_D);
  }

  private static SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T lifecyclePolicy() {
    SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T policy =
        new SxbNpcEquityBootstrapPlanLifecyclePolicyViewV1T();
    policy.setSchemaVersion(1L);
    policy.setCanonicalEncodingVersion(1L);
    policy.setPolicyVersion("npc-equity-lifecycle-v1");
    policy.setCompanyListingMinCompleteScans(2L);
    policy.setCompanyListingMinEconomicFlowProxy(100L);
    policy.setCompanyListingMinAssetProxy(200L);
    policy.setCompanyListingMinSectorCoveragePpm(300L);
    policy.setIndependentMarketSplitEnabled(true);
    policy.setIndependentMarketSplitMinMarketCount(3L);
    policy.setIndependentMarketSplitMinCoveragePpm(400L);
    policy.setIndependentMarketSplitMinEconomicFlowProxy(500L);
    policy.setIndependentMarketSplitMinAssetProxy(600L);
    policy.setTombstoneConsecutiveCompleteMissingScans(4L);
    policy.setOwnershipResolutionStableScans(5L);
    policy.setRebirthConsecutiveCompleteScans(6L);
    policy.setPartialHistoryMinValidScans(7L);
    policy.setMatureHistoryMinValidScans(8L);
    policy.setStaleAfterGameDays(9L);
    policy.setSuspensionCoverageThresholdPpm(10L);
    policy.setDelistReviewCoverageThresholdPpm(11L);
    policy.setDelistReviewConsecutiveCompleteScans(12L);
    policy.setPolicyHash(HASH_D);
    return policy;
  }
}
