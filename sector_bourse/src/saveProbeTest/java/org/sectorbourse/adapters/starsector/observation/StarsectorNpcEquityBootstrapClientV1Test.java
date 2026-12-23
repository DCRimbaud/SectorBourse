/*
 * 测试职责：验证 ABI126 typed 请求编码、策略结果映射和闭合失败。
 * 边界：只使用确定性值对象与假 typed 响应，不加载 DLL、不启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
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
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapValuationPolicyV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.SxbNpcEquityBootstrapPlanRequestV1KindV1;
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
    NpcEquityBootstrapValuationPolicyV1 valuationPolicy =
        new NpcEquityBootstrapValuationPolicyV1(
            "npc-equity-market-cap-anchor-v4",
            6_300_000_000L,
            20_000_000_000L,
            "3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1");
    EconomyCompanyProjectionPolicyV1 projectionPolicy =
        EconomyCompanyProjectionPolicyV1.defaultPolicy();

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
            new EconomySectorClassificationBatchV1(Collections.emptyList()));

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
  }

  @Test
  void valuationPolicyReturnsTypedRustPolicyAndRejectsMalformedPayload() {
    SxbNpcEquityBootstrapPlanValuationPolicyViewV1T policy =
        new SxbNpcEquityBootstrapPlanValuationPolicyViewV1T();
    policy.setPolicyVersion("npc-equity-market-cap-anchor-v4");
    policy.setMinimumMarketCapCredits(6_300_000_000L);
    policy.setMaximumMarketCapCredits(20_000_000_000L);
    policy.setPolicyHash("3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1");
    SxbOp126PlanNpcEquityBootstrapResultV1T result = new SxbOp126PlanNpcEquityBootstrapResultV1T();
    result.setValuationPolicy(policy);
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

    NpcEquityBootstrapValuationPolicyV1 decoded =
        client.valuationPolicy(6_300_000_000L, 20_000_000_000L);

    assertEquals("npc-equity-market-cap-anchor-v4", decoded.policyVersion());
    assertEquals(policy.getPolicyHash(), decoded.policyHash());
    assertFalse(decoded.minimumMarketCapCredits() <= 0L);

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

  private static EconomySectorClassificationBatchV1 classificationBatch() {
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            "market-a",
            "hegemony",
            "heavy_industry",
            Optional.of("heavy_industry"),
            OptionalLong.empty(),
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            OptionalLong.of(3_600_000_000L),
            OptionalLong.of(1_200_000_000L),
            OptionalLong.of(60_000L),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            OptionalLong.of(400L),
            OptionalLong.of(500L));
    EconomySectorClassificationV1 classification =
        EconomySectorClassificationV1.classified(
            observation,
            new EconomySectorDefinitionV1("heavy_industry", EconomySectorRoleV1.MANUFACTURING),
            "rule-heavy_industry",
            Collections.singletonList("rule-heavy_industry"),
            EconomyAggregationKeyV1.forFactionSector("hegemony", "heavy_industry"));
    return new EconomySectorClassificationBatchV1(Collections.singletonList(classification));
  }

  private static CampaignStartConfigurationV1 campaignConfiguration(
      NpcEquityBootstrapValuationPolicyV1 valuationPolicy) {
    return CampaignStartConfigurationV1.fromRustValidated(
        1,
        100L,
        10_000_000L,
        Price.ofRaw(10_000L),
        true,
        4,
        EconomyCompanyProjectionPolicyV1.defaultPolicy(),
        valuationPolicy.policyVersion(),
        valuationPolicy.minimumMarketCapCredits(),
        valuationPolicy.maximumMarketCapCredits(),
        valuationPolicy.policyHash(),
        HASH_D,
        new byte[] {1, 0, 0, 0});
  }
}
