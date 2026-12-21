/*
 * 测试职责：验证玩家运行时设置 ABI129 请求封装、六类严格投影与 fail-closed。
 * 边界：使用纯 JSON 与假原生响应，不读取 LunaLib、游戏设置文件或活体句柄。
 */
package org.sectorbourse.adapters.starsector.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;

class StarsectorPlayerSettingsPolicyProjectionV1Test {
  private static final String HASH_A =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
  private static final String HASH_B =
      "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";

  @Test
  void projectsAllSixPolicyOperationsAndForwardsMergedSettings() {
    Map<String, String> responses = new HashMap<String, String>();
    responses.put(
        "MARKET_RUNTIME",
        resolved(
            "MARKET_RUNTIME",
            "{\"multiInstrumentEnabled\":false,\"maximumInstrumentCount\":64,"
                + "\"synchronizedClockRequired\":true,"
                + "\"dynamicInstrumentRegistrationEnabled\":false,\"ticksPerDay\":4,"
                + "\"maximumCatchUpTicksPerFrame\":8,\"boardLotSize\":25}",
            "[\"MARKET_TICKS_PER_DAY_INVALID\"]"));
    responses.put("COMPANY", resolved("COMPANY", companyResult(), "[]"));
    responses.put("ORDER", resolved("ORDER", orderResult(), "[]"));
    responses.put("PRODUCT_INDEX", resolved("PRODUCT_INDEX", productIndexResult(), "[]"));
    responses.put("TERMINAL_TRADING", resolved("TERMINAL_TRADING", tradingResult(), "[]"));
    responses.put("COMMODITY_CONTRACT", resolved("COMMODITY_CONTRACT", commodityResult(), "[]"));

    List<String> requests = new ArrayList<String>();
    StarsectorPlayerSettingsPolicyProjectionV1 projection =
        new StarsectorPlayerSettingsPolicyProjectionV1(
            request -> {
              requests.add(request);
              Map<String, Object> root = StrictJson.parseObject(request);
              return responses.get((String) root.get("operation"));
            });

    String marketSettings = "{\"market\":{\"ticksPerDay\":4}}";
    StarsectorPlayerSettingsPolicyProjectionV1.MarketRuntimePolicyV1 market =
        projection.resolveMarketRuntime(marketSettings);
    assertFalse(market.multiInstrumentEnabled());
    assertEquals(64, market.maximumInstrumentCount());
    assertTrue(market.synchronizedClockRequired());
    assertFalse(market.dynamicInstrumentRegistrationEnabled());
    assertEquals(4, market.ticksPerDay());
    assertEquals(8, market.maximumCatchUpTicksPerFrame());
    assertEquals(25L, market.boardLotSize());
    assertEquals(1, market.warnings().size());
    assertEquals("MARKET_TICKS_PER_DAY_INVALID", market.warnings().get(0));
    Map<String, Object> firstRequest = StrictJson.parseObject(requests.get(0));
    assertEquals("MARKET_RUNTIME", firstRequest.get("operation"));
    assertEquals(StrictJson.parseObject(marketSettings), firstRequest.get("settings"));

    StarsectorPlayerSettingsPolicyProjectionV1.CompanyPolicyV1 company =
        projection.resolveCompany("{\"company\":{\"includePlayerOwned\":false}}");
    assertEquals(
        "npc-equity-operating-company-starsector-v2", company.projectionPolicy().policyVersion());
    assertFalse(company.projectionPolicy().allowPlayerOwned());
    assertTrue(company.projectionPolicy().allowBuilding());
    assertEquals(100_000_000L, company.bootstrapSharesOutstandingUnits());
    assertEquals("npc-equity-market-cap-anchor-v4", company.valuationPolicy().policyVersion());
    assertEquals(10_000_000_000L, company.valuationPolicy().minimumMarketCapCredits());
    assertEquals(30_000_000_000L, company.valuationPolicy().maximumMarketCapCredits());
    assertEquals(123_456L, company.bootstrapFallbackPrice().raw());

    StarsectorPlayerSettingsPolicyProjectionV1.OrderPolicyV1 order =
        projection.resolveOrder("{\"orders\":{\"maximumActiveOrdersPerAccount\":80}}");
    assertEquals("starsector-reservation-v1", order.reservationPolicy().policyId());
    assertEquals(100_000L, order.reservationPolicy().priceBufferBps().minorUnits());
    assertEquals(4_000_000L, order.reservationPolicy().impactBufferBps().minorUnits());
    assertEquals(100_000L, order.reservationPolicy().feeRateBps().minorUnits());
    assertEquals(10_000L, order.reservationPolicy().minimumFee().minorUnits());
    assertEquals("starsector-order-capacity-v1", order.capacityPolicy().policyId());
    assertEquals(80, order.capacityPolicy().maximumActiveOrdersPerAccount());

    StarsectorPlayerSettingsPolicyProjectionV1.ProductIndexPolicyV1 index =
        projection.resolveProductIndex("{\"index\":{}}");
    assertFalse(index.policy().compositeEnabled());
    assertTrue(index.policy().industryEnabled());
    assertFalse(index.policy().factionReadOnlyEnabled());
    assertEquals(3, index.policy().minimumGroupComponents());
    assertEquals(10, index.policy().maximumIndustryIndices());
    assertEquals(6, index.policy().maximumFactionIndices());

    StarsectorPlayerSettingsPolicyProjectionV1.TerminalTradingPolicyV1 trading =
        projection.resolveTerminalTrading("{\"trading\":{}}");
    assertEquals(2_500L, trading.settings().walletDepositCredits());
    assertEquals(3_000L, trading.settings().walletWithdrawalCredits());
    assertEquals(250L, trading.settings().primaryOrderQuantity());
    assertEquals(5_000L, trading.settings().secondaryOrderQuantity());
    assertFalse(trading.settings().marginLongEnabled());
    assertFalse(trading.settings().shortSellingEnabled());
    assertEquals(7, trading.settings().maximumMarginLeverageHalfUnits());
    assertEquals("DAY", trading.settings().defaultTimeInForce().name());
    assertEquals(2_500_000L, trading.settings().stopTriggerDiscountBps().minorUnits());
    assertEquals(0L, trading.settings().stopProtectionBps().minorUnits());

    StarsectorPlayerSettingsPolicyProjectionV1.CommodityContractPolicyV1 contract =
        projection.resolveCommodityContract("{\"contracts\":{}}");
    assertFalse(contract.enabled());
    assertTrue(contract.policyJson().contains("\"cycleGameDays\":90"));
    assertTrue(contract.policyJson().contains("\"settlementWindowGameDays\":10"));
    assertTrue(contract.policyJson().contains("\"multiplierUnits\":250"));
    assertEquals(6, requests.size());
  }

  @Test
  void projectsCompanyDisplayNamesCatalogOverridesAndStockOnlyScope() {
    Map<String, String> responses = new HashMap<String, String>();
    responses.put(
        "COMPANY_DISPLAY_NAME_OVERRIDES",
        resolved(
            "COMPANY_DISPLAY_NAME_OVERRIDES",
            "{\"chinese\":{\"company.a\":\"新名\","
                + "\"name:天工集团\":\"新天工智造\"},"
                + "\"english\":{\"company.a\":\"New Name\"}}",
            "[]"));
    responses.put(
        "COMPANY_CATALOG_OVERRIDES",
        resolved(
            "COMPANY_CATALOG_OVERRIDES",
            "{\"overrides\":{"
                + "\"company.v1.65605b7ce61c147f9bf38e7fac232211c46e6336a773d715fe0301b5df14c026\":"
                + "\"天穹民生\"}}",
            "[\"COMPANY_CATALOG_NAME_OVERRIDE_INVALID\"]"));
    responses.put(
        "STOCK_ONLY_PRODUCT_SCOPE",
        resolved("STOCK_ONLY_PRODUCT_SCOPE", "{\"stockOnlyMode\":false}", "[]"));
    StarsectorPlayerSettingsPolicyProjectionV1 projection =
        new StarsectorPlayerSettingsPolicyProjectionV1(
            request -> {
              Map<String, Object> root = StrictJson.parseObject(request);
              return responses.get((String) root.get("operation"));
            });

    StarsectorPlayerSettingsPolicyProjectionV1.CompanyDisplayNamePolicyV1 names =
        projection.resolveCompanyDisplayNames("{\"company\":{}}");
    assertEquals("新名", names.chinese().get("company.a"));
    assertEquals("新天工智造", names.chinese().get("name:天工集团"));
    assertEquals("New Name", names.english().get("company.a"));

    StarsectorPlayerSettingsPolicyProjectionV1.CompanyCatalogOverridesPolicyV1 catalog =
        projection.resolveCompanyCatalogOverrides("{\"companyNames\":{}}");
    assertEquals(
        "天穹民生",
        catalog
            .overrides()
            .get("company.v1.65605b7ce61c147f9bf38e7fac232211c46e6336a773d715fe0301b5df14c026"));
    assertEquals(1, catalog.warnings().size());
    assertEquals("COMPANY_CATALOG_NAME_OVERRIDE_INVALID", catalog.warnings().get(0));

    assertFalse(projection.resolveStockOnlyProductScope("{\"products\":{}}"));
  }

  @Test
  void rejectsInvalidAndNonCanonicalResponses() {
    StarsectorPlayerSettingsPolicyProjectionV1 invalid =
        new StarsectorPlayerSettingsPolicyProjectionV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"operation\":null,"
                    + "\"result\":null,\"warnings\":[],"
                    + "\"diagnosticCode\":\"SXB-PLAYER-SETTINGS-REQUEST\"}");
    assertThrows(IllegalArgumentException.class, () -> invalid.resolveMarketRuntime("{}"));

    String extraFieldMarket =
        "{\"multiInstrumentEnabled\":true,\"maximumInstrumentCount\":100,"
            + "\"synchronizedClockRequired\":true,"
            + "\"dynamicInstrumentRegistrationEnabled\":false,\"ticksPerDay\":1,"
            + "\"maximumCatchUpTicksPerFrame\":4,\"boardLotSize\":100,"
            + "\"unexpected\":true}";
    StarsectorPlayerSettingsPolicyProjectionV1 malformed =
        new StarsectorPlayerSettingsPolicyProjectionV1(
            request -> resolved("MARKET_RUNTIME", extraFieldMarket, "[]"));
    assertThrows(IllegalStateException.class, () -> malformed.resolveMarketRuntime("{}"));

    String wrongHashOrder = orderResult().replace(orderReservationHash(), HASH_A);
    StarsectorPlayerSettingsPolicyProjectionV1 hashMismatch =
        new StarsectorPlayerSettingsPolicyProjectionV1(
            request -> resolved("ORDER", wrongHashOrder, "[]"));
    assertThrows(IllegalStateException.class, () -> hashMismatch.resolveOrder("{}"));

    StarsectorPlayerSettingsPolicyProjectionV1 wrongOperation =
        new StarsectorPlayerSettingsPolicyProjectionV1(
            request -> resolved("COMPANY", marketResult(), "[]"));
    assertThrows(IllegalStateException.class, () -> wrongOperation.resolveMarketRuntime("{}"));
  }

  private static String resolved(String operation, String resultJson, String warningsJson) {
    return "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"operation\":\""
        + operation
        + "\",\"result\":"
        + resultJson
        + ",\"warnings\":"
        + warningsJson
        + ",\"diagnosticCode\":null}";
  }

  private static String marketResult() {
    return "{\"multiInstrumentEnabled\":true,\"maximumInstrumentCount\":100,"
        + "\"synchronizedClockRequired\":true,"
        + "\"dynamicInstrumentRegistrationEnabled\":false,\"ticksPerDay\":1,"
        + "\"maximumCatchUpTicksPerFrame\":4,\"boardLotSize\":100}";
  }

  private static String companyResult() {
    return "{\"projectionPolicy\":{\"policyVersion\":"
        + "\"npc-equity-operating-company-starsector-v2\","
        + "\"eligibleRoles\":[\"PRODUCTIVE\",\"PROCESSING\"],"
        + "\"eligibleKinds\":[\"INDUSTRY\"],\"allowPlayerOwned\":false,"
        + "\"allowNonFunctional\":true,\"allowBuilding\":true,"
        + "\"allowUpgrading\":true,\"policyHash\":\""
        + HASH_A
        + "\"},\"bootstrapSharesOutstandingUnits\":100000000,"
        + "\"valuationPolicy\":{\"policyVersion\":"
        + "\"npc-equity-market-cap-anchor-v4\","
        + "\"minimumMarketCapCredits\":10000000000,"
        + "\"maximumMarketCapCredits\":30000000000,\"policyHash\":\""
        + HASH_B
        + "\"},\"bootstrapFallbackPriceRaw\":123456}";
  }

  private static String orderResult() {
    return "{\"reservationPolicy\":{\"policyId\":\"starsector-reservation-v1\","
        + "\"priceBufferBpsMinorUnits\":100000,"
        + "\"impactBufferBpsMinorUnits\":4000000,"
        + "\"feeRateBpsMinorUnits\":100000,"
        + "\"minimumFeeMinorUnits\":10000,\"policyHash\":\""
        + orderReservationHash()
        + "\"},\"capacityPolicy\":{\"policyId\":\"starsector-order-capacity-v1\","
        + "\"maximumActiveOrdersPerAccount\":80}}";
  }

  private static String orderReservationHash() {
    OrderReservationPolicyV1 expected =
        new OrderReservationPolicyV1(
            "starsector-reservation-v1",
            org.sectorbourse.contracts.market.RateBps.ofBps(10),
            org.sectorbourse.contracts.market.RateBps.ofBps(400),
            org.sectorbourse.contracts.market.RateBps.ofBps(10),
            org.sectorbourse.contracts.ledger.Money.ofCredits(1));
    return expected.policyHash();
  }

  private static String productIndexResult() {
    return "{\"compositeEnabled\":false,\"industryEnabled\":true,"
        + "\"factionReadOnlyEnabled\":false,\"minimumGroupComponents\":3,"
        + "\"maximumIndustryIndices\":10,\"maximumFactionIndices\":6}";
  }

  private static String tradingResult() {
    return "{\"walletDepositCredits\":2500,\"walletWithdrawalCredits\":3000,"
        + "\"primaryOrderQuantity\":250,\"secondaryOrderQuantity\":5000,"
        + "\"marginLongEnabled\":false,\"shortSellingEnabled\":false,"
        + "\"maximumMarginLeverageHalfUnits\":7,\"defaultTimeInForce\":\"DAY\","
        + "\"stopTriggerDiscountMinorUnits\":2500000,"
        + "\"stopProtectionMinorUnits\":0}";
  }

  private static String commodityResult() {
    return "{\"enabled\":false,\"policyJson\":"
        + "\"{\\\"policyId\\\":\\\"commodity-contract-v1\\\","
        + "\\\"cycleGameDays\\\":90,\\\"settlementWindowGameDays\\\":10,"
        + "\\\"multiplierUnits\\\":250,"
        + "\\\"marginPolicyId\\\":\\\"commodity-margin-v1\\\"}\"}";
  }
}
