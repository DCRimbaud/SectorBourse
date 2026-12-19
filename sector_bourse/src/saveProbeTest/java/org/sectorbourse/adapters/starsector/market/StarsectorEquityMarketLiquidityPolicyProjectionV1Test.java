/*
 * 职责：验证 ABI89 请求编码、流动性策略严格还原、显式诊断和畸形响应拒绝。
 * 边界：只使用确定性纯值投影与假原生响应，不加载 native DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.modules.equity.EconomyCompanyProjectionService;

class StarsectorEquityMarketLiquidityPolicyProjectionV1Test {
  @Test
  void serializesRawCompanyEvidenceAndRestoresBoundedPolicy() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorEquityMarketLiquidityPolicyProjectionV1 port =
        new StarsectorEquityMarketLiquidityPolicyProjectionV1(
            request -> {
              captured.set(request);
              return projectedResponse();
            });
    EconomyCompanyProjectionV1 projection = projection();

    MarketLiquidityPolicyV1 policy = port.forCompany(projection, 6_300_000_000L);

    assertTrue(captured.get().contains("\"marketCapCredits\":6300000000"));
    assertTrue(
        captured
            .get()
            .contains("\"incomeMinorUnits\":" + projection.income().knownSumMinorUnits()));
    assertTrue(
        captured
            .get()
            .contains("\"upkeepMinorUnits\":" + projection.upkeep().knownSumMinorUnits()));
    assertTrue(
        captured
            .get()
            .contains("\"disruptionMinorUnits\":" + projection.disruption().knownSumMinorUnits()));
    assertTrue(captured.get().contains("\"marketCount\":1"));
    assertEquals(10_000L, policy.dailyLiquidityRate().ppm());
    assertEquals(7_000L, policy.totalSpreadRate().ppm());
    assertEquals(
        MarketLiquidityPolicyV1.DEFAULT_MAXIMUM_DAILY_VOLUME_UNITS,
        policy.maximumDailyVolumeUnits());
    assertEquals(89, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_EQUITY_MARKET_LIQUIDITY);
  }

  @Test
  void rejectsDiagnosticsMalformedFieldsAndInvalidDomainValues() {
    StarsectorEquityMarketLiquidityPolicyProjectionV1 invalid =
        new StarsectorEquityMarketLiquidityPolicyProjectionV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\"SXB-EQUITY-LIQUIDITY-INPUT\",\"policy\":null}");
    EconomyCompanyProjectionV1 projection = projection();
    IllegalArgumentException diagnostic =
        assertThrows(IllegalArgumentException.class, () -> invalid.forCompany(projection, 1L));
    assertEquals("SXB-EQUITY-LIQUIDITY-INPUT", diagnostic.getMessage());
    StarsectorEquityMarketLiquidityPolicyProjectionV1 extra =
        new StarsectorEquityMarketLiquidityPolicyProjectionV1(
            request -> projectedResponse().replace("\"policy\":", "\"extra\":true,\"policy\":"));
    assertThrows(IllegalStateException.class, () -> extra.forCompany(projection, 6_300_000_000L));
    StarsectorEquityMarketLiquidityPolicyProjectionV1 invalidRate =
        new StarsectorEquityMarketLiquidityPolicyProjectionV1(
            request -> projectedResponse().replace("10000", "0"));
    assertThrows(
        IllegalStateException.class, () -> invalidRate.forCompany(projection, 6_300_000_000L));
  }

  private static String projectedResponse() {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"diagnosticCode\":null,"
        + "\"policy\":{\"dailyLiquidityRatePpm\":10000,\"totalSpreadRatePpm\":7000,"
        + "\"maximumDailyVolumeUnits\":1000000000}}";
  }

  private static EconomyCompanyProjectionV1 projection() {
    EconomyIndustryObservationV1 observation =
        new EconomyIndustryObservationV1(
            "market-a",
            "hegemony",
            "heavy-industry",
            Optional.of("Heavy Industry"),
            OptionalLong.empty(),
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            OptionalLong.of(1_000_000L),
            OptionalLong.of(1_000_000L),
            OptionalLong.empty(),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyList(),
            OptionalLong.empty(),
            OptionalLong.empty());
    EconomySectorClassificationV1 classification =
        EconomySectorClassificationV1.classified(
            observation,
            new EconomySectorDefinitionV1("heavy_industry", EconomySectorRoleV1.MANUFACTURING),
            "test:heavy-industry",
            Collections.singletonList("test:heavy-industry"),
            EconomyAggregationKeyV1.forFactionSector("hegemony", "heavy_industry"));
    EconomyCompanyProjectionBatchV1 batch =
        new EconomyCompanyProjectionService()
            .project(
                new EconomySectorClassificationBatchV1(Collections.singletonList(classification)),
                12L);
    return batch.companies().get(0);
  }
}
