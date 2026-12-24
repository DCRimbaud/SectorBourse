/*
 * 测试职责：验证产品目录观测的生产扫描前置门控和故事市场过滤。
 * 边界：只使用纯值输入，不加载游戏、DLL 或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class StarsectorProductCatalogObservationAdapterV1Test {
  @Test
  void partialEconomyScanCannotPublishZeroSampleObservations() {
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorProductCatalogObservationAdapterV1.requireCompleteScan(false));
    StarsectorProductCatalogObservationAdapterV1.requireCompleteScan(true);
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
