/*
 * 测试职责：验证模型市场活动量的确定性、边界和与冻结基础量的关系。
 * 边界：只测试纯值投影，不访问游戏、UI、存档或真实成交。
 */
package org.sectorbourse.modules.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.contracts.runtime.MarketActivityProjectionV1;
import org.sectorbourse.testfixtures.ParticipantTestContextFactoryV1;

class MarketActivityProjectionV1Test {
  @Test
  void projectionIsDeterministicAndBoundedByDailyActivity() {
    Quantity base = Quantity.ofUnits(120_000L);

    long first = MarketActivityProjectionV1.estimateTick(base, 12, null, "equity:alpha", 4L, 3L);
    long second = MarketActivityProjectionV1.estimateTick(base, 12, null, "equity:alpha", 4L, 3L);

    assertEquals(first, second);
    assertTrue(first > 0L);
    assertTrue(first <= base.units());
  }

  @Test
  void differentTicksDoNotReuseOneConstantBar() {
    Quantity base = Quantity.ofUnits(120_000L);

    long first = MarketActivityProjectionV1.estimateTick(base, 12, null, "equity:alpha", 4L, 0L);
    long second = MarketActivityProjectionV1.estimateTick(base, 12, null, "equity:alpha", 4L, 1L);

    assertTrue(first != second);
  }

  @Test
  void participantStressAndSourcesChangeActivityBeyondTheTickPulse() {
    Quantity base = Quantity.ofUnits(10_000_000L);
    ParticipantMarketContextV1 stressed = context("deficit", -2_000_000L);
    ParticipantMarketContextV1 recovered = context("recovery", 2_000_000L);

    long stressedActivity =
        MarketActivityProjectionV1.estimateTick(base, 1, stressed, "equity:alpha", 4L, 0L);
    long recoveredActivity =
        MarketActivityProjectionV1.estimateTick(base, 1, recovered, "equity:alpha", 4L, 0L);

    assertNotEquals(stressedActivity, recoveredActivity);
  }

  @Test
  void zeroBaseAndInvalidDimensionsFailClosed() {
    assertEquals(
        0L,
        MarketActivityProjectionV1.estimateTick(
            Quantity.ofUnits(0L), 12, null, "equity:alpha", 4L, 3L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketActivityProjectionV1.estimateTick(
                Quantity.ofUnits(100L), 0, null, "equity:alpha", 4L, 3L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketActivityProjectionV1.estimateTick(
                Quantity.ofUnits(100L), 12, null, "equity:alpha", -1L, 3L));
  }

  @Test
  void modelSourceVersionChangesWhenFormulaExpands() {
    assertEquals(2L, MarketActivityProjectionV1.SOURCE_VERSION);
  }

  private static ParticipantMarketContextV1 context(String sourceId, long pressureBps) {
    PublicMarketSignalBatchV1 batch = batch(sourceId, pressureBps);
    return ParticipantTestContextFactoryV1.context("equity:alpha", 10L, batch.signals());
  }

  private static PublicMarketSignalBatchV1 batch(String sourceId, long pressureBps) {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.COMMODITY_DEFICIT,
            sourceId,
            10L,
            "market-a",
            "faction-a",
            Optional.of("commodity-a"),
            RatePpm.ofPpm(30_000L),
            RateBps.ofMinorUnits(pressureBps),
            RatePpm.ofUnitInterval(250_000L),
            RatePpm.ofUnitInterval(50_000L),
            RatePpm.ofUnitInterval(800_000L),
            3);
    return new PublicMarketSignalBatchV1("equity:alpha", Arrays.asList(signal));
  }
}
