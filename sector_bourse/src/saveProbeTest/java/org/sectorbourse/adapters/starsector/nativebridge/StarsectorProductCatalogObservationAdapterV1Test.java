/*
 * 测试职责：验证 EconomyAPI 产品目录观测的来源消失比较和稳定排序。
 * 边界：只使用严格 JSON 夹具，不加载游戏、DLL 或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;

class StarsectorProductCatalogObservationAdapterV1Test {
  @Test
  void missingKeysComparesSourceAndCommodityAndSortsCanonically() {
    String previous =
        "{\"commodities\":["
            + "{\"key\":{\"sourceModId\":\"z\",\"commodityId\":\"ore\"}},"
            + "{\"key\":{\"sourceModId\":\"aa\",\"commodityId\":\"ore\"}}]}";
    List<Map<String, Object>> missing =
        StarsectorProductCatalogObservationAdapterV1.missingKeys(
            previous, new HashSet<String>(Collections.singletonList("aa\u0000ore")));

    assertEquals(1, missing.size());
    assertEquals("z", missing.get(0).get("sourceModId"));
    assertEquals("ore", missing.get(0).get("commodityId"));
  }

  @Test
  void missingKeysIsEmptyWithoutPreviousCatalogAndRejectsMalformedShape() {
    assertEquals(
        Collections.emptyList(),
        StarsectorProductCatalogObservationAdapterV1.missingKeys(null, Collections.emptySet()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorProductCatalogObservationAdapterV1.missingKeys(
                "{\"commodities\":{}}", Collections.emptySet()));
  }

  @Test
  void partialEconomyScanCannotPublishZeroSampleObservations() {
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorProductCatalogObservationAdapterV1.requireCompleteScan(false));
    StarsectorProductCatalogObservationAdapterV1.requireCompleteScan(true);
  }

  @Test
  void previousCatalogPolicyAndVenueAreReusedWithoutPolicyHash() {
    Map<String, Object> catalog =
        StrictJson.parseObject(
            "{\"policy\":{\"policyId\":\"custom-policy\","
                + "\"minimumHistoryGameDays\":31,\"minimumActiveTradeDays\":21,"
                + "\"minimumProductionMarkets\":2,\"minimumDemandMarkets\":2,"
                + "\"minimumEconomicScale\":7},"
                + "\"venue\":{\"venueId\":\"custom-venue\","
                + "\"jurisdictionId\":\"core\","
                + "\"prohibitedCommodities\":["
                + "{\"sourceModId\":\"vanilla\",\"commodityId\":\"drugs\"}],"
                + "\"policyHash\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                + "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}}");
    Map<String, Object> policy = StarsectorProductCatalogObservationAdapterV1.policy(catalog);
    Map<String, Object> venue = StarsectorProductCatalogObservationAdapterV1.venue(catalog);

    assertEquals("custom-policy", policy.get("policyId"));
    assertEquals(31L, policy.get("minimumHistoryGameDays"));
    assertEquals("custom-venue", venue.get("venueId"));
    assertEquals(1, ((List<?>) venue.get("prohibitedCommodities")).size());
    assertFalse(venue.containsKey("policyHash"));
  }

  @Test
  void storyAndInvalidMissionMarketsAreNotNormalSamples() {
    assertTrue(
        StarsectorProductCatalogObservationAdapterV1.isStoryOrTemporaryMarket(
            true, Collections.emptySet()));
    assertTrue(
        StarsectorProductCatalogObservationAdapterV1.isStoryOrTemporaryMarket(
            false, Arrays.asList("story", "economy")));
    assertFalse(
        StarsectorProductCatalogObservationAdapterV1.isStoryOrTemporaryMarket(
            false, Arrays.asList("economy", "military")));
  }
}
