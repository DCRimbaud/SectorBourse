/*
 * 测试职责：验证跨市场商品证据的可空字段、哈希变化和负值拒绝。
 * 边界：只测试不可变 DTO，不加载游戏 API 或正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** 商品跨市场观察 DTO 测试。 */
class GameCommodityObservationCrossMarketTest {
  @Test
  void crossMarketEvidenceRoundTripsAndChangesTheSourceHash() {
    GameCommodityObservation baseline = observation(OptionalLong.empty(), OptionalLong.empty());
    GameCommodityObservation enriched =
        observation(OptionalLong.of(250_000L), OptionalLong.of(1_235_000L));

    assertEquals(250_000L, enriched.exportMarketSharePpm().getAsLong());
    assertEquals(1_235_000L, enriched.marketValueRaw().getAsLong());
    assertNotEquals(baseline.sourceHash(), enriched.sourceHash());
  }

  @Test
  void negativeCrossMarketEvidenceFailsClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () -> observation(OptionalLong.of(-1L), OptionalLong.empty()));
  }

  private static GameCommodityObservation observation(
      OptionalLong exportSharePpm, OptionalLong marketValueRaw) {
    return new GameCommodityObservation(
        "ore",
        "Ore",
        "vanilla",
        Collections.<String>emptyList(),
        15,
        10,
        20,
        30L,
        100_000L,
        120_000L,
        80_000L,
        100,
        200,
        2,
        0,
        false,
        true,
        false,
        exportSharePpm,
        OptionalLong.of(400_000L),
        OptionalLong.of(1_000L),
        OptionalLong.of(500L),
        marketValueRaw,
        OptionalLong.of(1_002_500L));
  }
}
