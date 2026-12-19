/*
 * 测试职责：验证跨日公开信号在事件 API 不再返回时仍按有效期保留，并允许新日载荷刷新同一来源。
 * 边界：只使用已提交参与者上下文和内存信号，不加载游戏或正式存档。
 */

package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.modules.participant.ParticipantMarketBootstrapServiceV1;
import org.sectorbourse.modules.participant.TestPublicMarketSignalInterpreterPortV1;
import org.sectorbourse.testfixtures.TestConflictAdaptationEngineV1;
import org.sectorbourse.testfixtures.TestParticipantFlowCalculatorV1;
import org.sectorbourse.testfixtures.TestParticipantMarketDayPlanPortV1;

/** 市场日开盘公开信号合并测试。 */
class StarsectorMarketDayOpenSourceSignalMergeTest {
  @Test
  void previousSignalSurvivesWhileCurrentApiReturnsEmpty() {
    ParticipantMarketContextV1 context = context(signal("source-old", 10L, 5, -1_000_000L));

    List<PublicMarketSignalV1> day11 =
        StarsectorMarketDayOpenSource.mergeActiveSignals(Optional.of(context), null, 11L);
    List<PublicMarketSignalV1> day15 =
        StarsectorMarketDayOpenSource.mergeActiveSignals(Optional.of(context), null, 15L);
    List<PublicMarketSignalV1> day16 =
        StarsectorMarketDayOpenSource.mergeActiveSignals(Optional.of(context), null, 16L);

    assertEquals(1, day11.size());
    assertEquals(1, day15.size());
    assertEquals(0, day16.size());
  }

  @Test
  void currentDayPayloadRefreshesTheSameStableSource() {
    ParticipantMarketContextV1 context = context(signal("source-stable", 10L, 5, -1_000_000L));
    PublicMarketSignalBatchV1 refreshed =
        new PublicMarketSignalBatchV1(
            "equity:a", Collections.singletonList(signal("source-stable", 11L, 3, -3_000_000L)));

    List<PublicMarketSignalV1> merged =
        StarsectorMarketDayOpenSource.mergeActiveSignals(Optional.of(context), refreshed, 11L);

    assertEquals(1, merged.size());
    assertEquals(11L, merged.get(0).sourceDay());
    assertEquals(-3_000_000L, merged.get(0).pressureDeltaBps().minorUnits());
  }

  @Test
  void disappearedMarketConditionEmitsOneInverseRecoverySignal() {
    PublicMarketSignalV1 condition =
        signal(
            "sxb.condition.source-a", PublicMarketSignalKindV1.MARKET_STRESS, 10L, 5, -1_000_000L);
    ParticipantMarketContextV1 context = context(condition);

    List<PublicMarketSignalV1> recovered =
        StarsectorMarketDayOpenSource.mergeActiveSignals(Optional.of(context), null, 11L);
    ParticipantMarketContextV1 recoveryContext = context(recovered.get(0));
    List<PublicMarketSignalV1> nextDay =
        StarsectorMarketDayOpenSource.mergeActiveSignals(Optional.of(recoveryContext), null, 12L);

    assertEquals(1, recovered.size());
    assertEquals(PublicMarketSignalKindV1.MARKET_RECOVERY, recovered.get(0).kind());
    assertTrue(recovered.get(0).sourceId().endsWith(".recovery"));
    assertTrue(recovered.get(0).sourceId().length() <= 96);
    assertEquals(1_000_000L, recovered.get(0).pressureDeltaBps().minorUnits());
    assertEquals(11L, recovered.get(0).sourceDay());
    assertEquals(1, nextDay.size());
    assertEquals(recovered.get(0).sourceId(), nextDay.get(0).sourceId());
    assertEquals(11L, nextDay.get(0).sourceDay());
  }

  @Test
  void conditionReappearanceDropsItsRecoverySignal() {
    PublicMarketSignalV1 recovery =
        signal(
            "sxb.condition.source-a.recovery",
            PublicMarketSignalKindV1.MARKET_RECOVERY,
            11L,
            5,
            1_000_000L);
    ParticipantMarketContextV1 context = context(recovery);
    PublicMarketSignalV1 activeCondition =
        signal(
            "sxb.condition.source-a", PublicMarketSignalKindV1.MARKET_STRESS, 12L, 5, -1_000_000L);

    List<PublicMarketSignalV1> merged =
        StarsectorMarketDayOpenSource.mergeActiveSignals(
            Optional.of(context),
            new PublicMarketSignalBatchV1("equity:a", Collections.singletonList(activeCondition)),
            12L);

    assertEquals(1, merged.size());
    assertEquals(activeCondition.sourceId(), merged.get(0).sourceId());
    assertFalse(merged.get(0).sourceId().endsWith(".recovery"));
  }

  private static ParticipantMarketContextV1 context(PublicMarketSignalV1 signal) {
    return new ParticipantMarketBootstrapServiceV1(
            TestPublicMarketSignalInterpreterPortV1.INSTANCE,
            TestParticipantFlowCalculatorV1.INSTANCE,
            TestConflictAdaptationEngineV1.INSTANCE,
            TestParticipantMarketDayPlanPortV1.INSTANCE)
        .create(
            "0000000001",
            "equity:a",
            signal.sourceDay(),
            42L,
            10_000_000L,
            1_000_000L,
            repeat('a'),
            repeat('b'),
            Optional.<String>empty(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            new PublicMarketSignalBatchV1("equity:a", Collections.singletonList(signal)),
            Optional.<ParticipantMarketContextV1>empty())
        .context();
  }

  private static PublicMarketSignalV1 signal(
      String sourceId, long sourceDay, int expiresAfterDays, long pressureBps) {
    return signal(
        sourceId,
        PublicMarketSignalKindV1.INDUSTRY_DISRUPTION,
        sourceDay,
        expiresAfterDays,
        pressureBps);
  }

  private static PublicMarketSignalV1 signal(
      String sourceId,
      PublicMarketSignalKindV1 kind,
      long sourceDay,
      int expiresAfterDays,
      long pressureBps) {
    return PublicMarketSignalV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        kind,
        sourceId,
        sourceDay,
        "market-a",
        "faction-a",
        Optional.of("commodity-a"),
        RatePpm.ofPpm(100_000L),
        RateBps.ofMinorUnits(pressureBps),
        RatePpm.ofUnitInterval(250_000L),
        RatePpm.ofUnitInterval(50_000L),
        RatePpm.ofUnitInterval(800_000L),
        expiresAfterDays);
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
