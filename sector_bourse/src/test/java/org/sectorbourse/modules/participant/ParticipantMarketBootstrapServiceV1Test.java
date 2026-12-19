/*
 * 文件职责：验证生产公开信号到参与者 tick 零输入的确定性绑定。
 * 边界：仅使用内存值对象，不读取游戏或存档。
 */
package org.sectorbourse.modules.participant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ConflictAdaptationPolicyV1;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextCodecV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextHashVerifier;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.testfixtures.TestConflictAdaptationEngineV1;
import org.sectorbourse.testfixtures.TestParticipantFlowCalculatorV1;
import org.sectorbourse.testfixtures.TestParticipantMarketDayPlanPortV1;

/** 生产参与者 bootstrap 服务测试。 */
class ParticipantMarketBootstrapServiceV1Test {
  private final ParticipantMarketBootstrapServiceV1 service =
      new ParticipantMarketBootstrapServiceV1(
          TestPublicMarketSignalInterpreterPortV1.INSTANCE,
          TestParticipantFlowCalculatorV1.INSTANCE,
          TestConflictAdaptationEngineV1.INSTANCE,
          TestParticipantMarketDayPlanPortV1.INSTANCE);

  @Test
  void activeSignalChangesProjectionAndClosesAllIdentities() {
    ParticipantMarketBootstrapServiceV1.ResultV1 stressed =
        service.create(
            "0000000001",
            "equity:a",
            10L,
            42L,
            10_000_000L,
            1_000_000L,
            repeat('a'),
            repeat('b'),
            Optional.<String>empty(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            batch("deficit-a", -2_000_000L),
            Optional.<ParticipantMarketContextV1>empty());
    ParticipantMarketBootstrapServiceV1.ResultV1 recovered =
        service.create(
            "0000000001",
            "equity:a",
            10L,
            42L,
            10_000_000L,
            1_000_000L,
            repeat('a'),
            repeat('b'),
            Optional.<String>empty(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            batch("recovery-a", 2_000_000L),
            Optional.<ParticipantMarketContextV1>empty());

    assertEquals("equity:a", stressed.openInput().instrumentId());
    assertEquals(10L, stressed.openInput().dayId());
    assertEquals(stressed.state().stateHash(), stressed.openInput().participantStateHash());
    assertEquals(
        stressed.projection().liquidityInput().inputHash(), stressed.liquidityInput().inputHash());
    assertTrue(stressed.eventInput().isPresent());
    assertNotEquals(
        stressed.projection().observation().flowPressureBps(),
        recovered.projection().observation().flowPressureBps());
  }

  @Test
  void repeatedCreationIsDeterministic() {
    PublicMarketSignalBatchV1 batch = batch("event-a", -1_000_000L);
    ParticipantMarketBootstrapServiceV1.ResultV1 first = create(batch);
    ParticipantMarketBootstrapServiceV1.ResultV1 second = create(batch);

    assertEquals(first.openInput().inputHash(), second.openInput().inputHash());
    assertEquals(first.state().stateHash(), second.state().stateHash());
    assertEquals(
        first.projection().liquidityInput().inputHash(),
        second.projection().liquidityInput().inputHash());
  }

  @Test
  void marketContextRoundTripsThroughVersionedCodec() {
    PublicMarketSignalBatchV1 batch = batch("event-a", -1_000_000L);
    ParticipantMarketBootstrapServiceV1.ResultV1 result = create(batch);
    ConflictAdaptationPolicyV1 conflictPolicy = ConflictAdaptationPolicyV1.currentDefault();
    ConflictAdaptationStateV1 conflictState =
        ConflictAdaptationStateV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            "equity:a",
            10L,
            1L,
            conflictPolicy.policyHash(),
            RatePpm.ofUnitInterval(500_000L),
            RateBps.ofMinorUnits(5_000_000L),
            RatePpm.ofUnitInterval(100_000L),
            RatePpm.ofUnitInterval(50_000L),
            RateBps.ofMinorUnits(1_000_000L),
            Collections.<String>emptyList());
    ParticipantMarketContextV1 context =
        ParticipantMarketContextV1.create(
            result.openInput(), result.state(), result.policy(), conflictState, batch.signals());
    String encoded = ParticipantMarketContextCodecV1.encode(context);
    ParticipantMarketContextV1 decoded = ParticipantMarketContextCodecV1.decode(encoded);

    assertEquals(context.contextHash(), decoded.contextHash());
    assertEquals(context.contextHash(), ParticipantMarketContextHashVerifier.recompute(decoded));
    assertEquals(encoded, ParticipantMarketContextCodecV1.encode(decoded));
  }

  @Test
  void previousContextCarriesAppliedDamageAcrossOneMarketDay() {
    ParticipantMarketBootstrapServiceV1.ResultV1 first =
        service.create(
            "0000000001",
            "equity:a",
            10L,
            42L,
            10_000_000L,
            1_000_000L,
            repeat('a'),
            repeat('b'),
            Optional.<String>empty(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            damageBatch("damage-a", 10L),
            Optional.<ParticipantMarketContextV1>empty());
    ParticipantMarketBootstrapServiceV1.ResultV1 second =
        service.create(
            "0000000001",
            "equity:a",
            11L,
            42L,
            10_000_000L,
            1_000_000L,
            repeat('a'),
            repeat('b'),
            Optional.of(first.context().contextHash()),
            first.liquidityInput().inputHash(),
            damageBatch("damage-a", 10L),
            Optional.of(first.context()));

    assertEquals(1, first.context().conflictState().appliedDamageSourceHashes().size());
    assertTrue(first.context().conflictState().materialDamageSurpriseBps().minorUnits() > 0L);
    assertEquals(1, second.context().conflictState().appliedDamageSourceHashes().size());
    assertEquals(0L, second.context().conflictState().materialDamageSurpriseBps().minorUnits());
  }

  @Test
  void sourceDayPressureIsAppliedOnceWhileTheSourceRemainsActive() {
    PublicMarketSignalBatchV1 batch = batchAtDay("event-once", 10L, -1_000_000L);
    PublicMarketSignalBatchV1 refreshedWithoutNewPayload =
        batchAtDay("event-once", 11L, -1_000_000L);
    ParticipantMarketBootstrapServiceV1.ResultV1 first = create(batch);
    ParticipantMarketBootstrapServiceV1.ResultV1 second =
        service.create(
            "0000000001",
            "equity:a",
            11L,
            42L,
            10_000_000L,
            1_000_000L,
            repeat('a'),
            repeat('b'),
            Optional.of(first.context().contextHash()),
            first.liquidityInput().inputHash(),
            refreshedWithoutNewPayload,
            Optional.of(first.context()));

    assertTrue(first.eventInput().isPresent());
    assertFalse(second.eventInput().isPresent());
    assertEquals(1, second.context().sourceSignals().size());
    assertEquals(11L, second.context().sourceSignals().get(0).sourceDay());
  }

  @Test
  void sourceDayPressureIsReappliedWhenTheSameSourcePayloadChanges() {
    ParticipantMarketBootstrapServiceV1.ResultV1 first =
        create(batchAtDay("event-change", 10L, -1_000_000L));
    ParticipantMarketBootstrapServiceV1.ResultV1 second =
        service.create(
            "0000000001",
            "equity:a",
            11L,
            42L,
            10_000_000L,
            1_000_000L,
            repeat('a'),
            repeat('b'),
            Optional.of(first.context().contextHash()),
            first.liquidityInput().inputHash(),
            batchAtDay("event-change", 11L, -2_000_000L),
            Optional.of(first.context()));

    assertTrue(second.eventInput().isPresent());
    assertEquals(-1_600_000L, second.eventInput().get().pressureDeltaBps().minorUnits());
  }

  @Test
  void noActiveSignalStillCreatesParticipantContext() {
    ParticipantMarketBootstrapServiceV1.ResultV1 result =
        service.create(
            "0000000001",
            "equity:a",
            10L,
            42L,
            10_000_000L,
            1_000_000L,
            repeat('a'),
            repeat('b'),
            Optional.<String>empty(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            Optional.<PublicMarketSignalBatchV1>empty(),
            Optional.<ParticipantMarketContextV1>empty());

    assertEquals(10L, result.context().openInput().dayId());
    assertEquals(1L, result.state().stateVersion());
    assertEquals(1L, result.openInput().instrumentStateVersion());
    assertFalse(result.eventInput().isPresent());
    assertTrue(result.context().sourceSignals().isEmpty());
    assertEquals(result.state().stateHash(), result.openInput().participantStateHash());
    ParticipantMarketContextV1 decoded =
        ParticipantMarketContextCodecV1.decode(
            ParticipantMarketContextCodecV1.encode(result.context()));
    assertEquals(result.context().contextHash(), decoded.contextHash());
    assertTrue(decoded.sourceSignals().isEmpty());
  }

  @Test
  void legacyV1ContextCanAdvanceIntoTheV2Policy() {
    ParticipantMarketContextV1 legacy = legacyContext(10L);

    ParticipantMarketBootstrapServiceV1.ResultV1 next =
        service.create(
            "0000000001",
            "equity:a",
            11L,
            42L,
            10_000_000L,
            1_000_000L,
            repeat('a'),
            repeat('b'),
            Optional.of(legacy.contextHash()),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            Optional.<PublicMarketSignalBatchV1>empty(),
            Optional.of(legacy));

    assertEquals(2L, next.policy().participantPolicyVersion());
    assertEquals("participant-flow-v2", next.policy().modelVersion());
    assertEquals(11L, next.context().openInput().dayId());
    assertEquals(next.state().stateHash(), next.openInput().participantStateHash());
    assertEquals(
        next.context().contextHash(),
        ParticipantMarketContextHashVerifier.recompute(next.context()));
  }

  @Test
  void noActiveSignalStillProducesDaySpecificPricePressure() {
    ParticipantMarketBootstrapServiceV1.ResultV1 first =
        noSignalResult(
            10L,
            Optional.<ParticipantMarketContextV1>empty(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    ParticipantMarketBootstrapServiceV1.ResultV1 second =
        noSignalResult(
            11L, Optional.of(first.context()), first.projection().liquidityInput().inputHash());

    assertFalse(
        first
            .projection()
            .observation()
            .flowPressureBps()
            .equals(second.projection().observation().flowPressureBps()));
  }

  @Test
  void previousContextAdvancesAcrossLongGapWithoutNewSignals() {
    PublicMarketSignalBatchV1 batch = damageBatch("damage-gap", 10L);
    ParticipantMarketBootstrapServiceV1.ResultV1 first =
        service.create(
            "0000000001",
            "equity:a",
            10L,
            42L,
            10_000_000L,
            1_000_000L,
            repeat('a'),
            repeat('b'),
            Optional.<String>empty(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            batch,
            Optional.<ParticipantMarketContextV1>empty());
    ParticipantMarketBootstrapServiceV1.ResultV1 second =
        service.create(
            "0000000001",
            "equity:a",
            20L,
            42L,
            10_000_000L,
            1_000_000L,
            repeat('a'),
            repeat('b'),
            Optional.of(first.context().contextHash()),
            first.liquidityInput().inputHash(),
            Optional.<PublicMarketSignalBatchV1>empty(),
            Optional.of(first.context()));

    assertEquals(20L, second.context().openInput().dayId());
    assertEquals(11L, second.state().stateVersion());
    assertEquals(11L, second.openInput().instrumentStateVersion());
    assertEquals(0L, second.context().conflictState().warIntensityPpm().ppm());
    assertEquals(0L, second.context().conflictState().warAdaptationPpm().ppm());
    assertTrue(second.context().sourceSignals().isEmpty());
    assertEquals(
        second.context().contextHash(),
        ParticipantMarketContextHashVerifier.recompute(second.context()));
  }

  private ParticipantMarketBootstrapServiceV1.ResultV1 create(PublicMarketSignalBatchV1 batch) {
    return service.create(
        "0000000001",
        "equity:a",
        10L,
        42L,
        10_000_000L,
        1_000_000L,
        repeat('a'),
        repeat('b'),
        Optional.<String>empty(),
        MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
        batch,
        Optional.<ParticipantMarketContextV1>empty());
  }

  private ParticipantMarketBootstrapServiceV1.ResultV1 noSignalResult(
      long dayId,
      Optional<ParticipantMarketContextV1> previousContext,
      String previousLiquidityHash) {
    return service.create(
        "0000000001",
        "equity:a",
        dayId,
        42L,
        10_000_000L,
        1_000_000L,
        repeat('a'),
        repeat('b'),
        previousContext.isPresent()
            ? Optional.of(previousContext.get().contextHash())
            : Optional.<String>empty(),
        previousLiquidityHash,
        Optional.<PublicMarketSignalBatchV1>empty(),
        previousContext);
  }

  private static PublicMarketSignalBatchV1 batch(String sourceId, long pressureBps) {
    return batchAtDay(sourceId, 10L, pressureBps);
  }

  private static PublicMarketSignalBatchV1 batchAtDay(
      String sourceId, long sourceDay, long pressureBps) {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.COMMODITY_DEFICIT,
            sourceId,
            sourceDay,
            "market-a",
            "faction-a",
            Optional.of("commodity-a"),
            RatePpm.ofPpm(30_000L),
            RateBps.ofMinorUnits(pressureBps),
            RatePpm.ofUnitInterval(250_000L),
            RatePpm.ofUnitInterval(50_000L),
            RatePpm.ofUnitInterval(800_000L),
            3);
    return new PublicMarketSignalBatchV1("equity:a", Arrays.asList(signal));
  }

  private static PublicMarketSignalBatchV1 damageBatch(String sourceId, long sourceDay) {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.INDUSTRY_DISRUPTION,
            sourceId,
            sourceDay,
            "market-a",
            "faction-a",
            Optional.of("commodity-a"),
            RatePpm.ofPpm(40_000L),
            RateBps.ofMinorUnits(-2_000_000L),
            RatePpm.ofUnitInterval(300_000L),
            RatePpm.ofUnitInterval(100_000L),
            RatePpm.ofUnitInterval(900_000L),
            Optional.of(RatePpm.ofUnitInterval(500_000L)),
            Optional.of(RatePpm.ofUnitInterval(300_000L)),
            Optional.of(RatePpm.ofUnitInterval(200_000L)),
            Optional.of(RatePpm.ofUnitInterval(100_000L)),
            Optional.of(RateBps.ofMinorUnits(20_000_000L)),
            Optional.of(RatePpm.ofUnitInterval(700_000L)),
            5);
    return new PublicMarketSignalBatchV1("equity:a", Collections.singletonList(signal));
  }

  private static ParticipantMarketContextV1 legacyContext(long dayId) {
    ParticipantFlowPolicyV1 policy = legacyPolicy();
    ParticipantFlowStateV1 state =
        ParticipantFlowStateV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            "equity:a",
            dayId,
            1L,
            policy.modelVersion(),
            "0000000001",
            RatePpm.ofUnitInterval(200_000L),
            RatePpm.ofPpm(20_000L),
            RatePpm.ofPpm(-10_000L),
            RatePpm.ofUnitInterval(500_000L),
            RatePpm.ofUnitInterval(250_000L),
            Quantity.ofUnits(10_000L),
            RatePpm.ofUnitInterval(500_000L),
            RateBps.ofMinorUnits(0L),
            RatePpm.ofUnitInterval(250_000L),
            RatePpm.ofUnitInterval(150_000L),
            policy.policyHash());
    ParticipantOpenInput open =
        ParticipantOpenInput.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            "legacy-open",
            "equity:a",
            repeat('a'),
            dayId,
            "0000000001",
            42L,
            policy.policyHash(),
            1L,
            1L,
            state.stateHash(),
            Optional.<String>empty(),
            repeat('b'),
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            RatePpm.ofPpm(0L),
            RatePpm.ofPpm(0L),
            RatePpm.ofPpm(0L),
            RatePpm.ofUnitInterval(300_000L),
            RatePpm.ofUnitInterval(400_000L),
            RatePpm.ofUnitInterval(100_000L),
            RateBps.ofMinorUnits(0L),
            RatePpm.ofUnitInterval(0L),
            RatePpm.ofUnitInterval(0L),
            Quantity.ofUnits(100_000L),
            org.sectorbourse.contracts.market.DataQuality.VALID);
    ConflictAdaptationStateV1 conflict =
        TestConflictAdaptationEngineV1.INSTANCE.initialize(
            ConflictAdaptationPolicyV1.currentDefault(),
            "equity:a",
            dayId,
            Collections.<PublicMarketSignalV1>emptyList());
    return ParticipantMarketContextV1.create(
        open, state, policy, conflict, Collections.<PublicMarketSignalV1>emptyList());
  }

  private static ParticipantFlowPolicyV1 legacyPolicy() {
    return ParticipantFlowPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        1L,
        "participant-flow-v1",
        RatePpm.ofPpm(500_000L),
        RatePpm.ofUnitInterval(800_000L),
        RatePpm.ofUnitInterval(700_000L),
        RateBps.ofMinorUnits(5_000L),
        RateBps.ofMinorUnits(4_000L),
        RateBps.ofMinorUnits(3_000L),
        RateBps.ofMinorUnits(100_000L),
        RatePpm.ofUnitInterval(50_000L),
        RatePpm.ofUnitInterval(200_000L),
        RatePpm.ofUnitInterval(250_000L),
        RatePpm.ofUnitInterval(150_000L),
        RatePpm.ofUnitInterval(900_000L),
        RatePpm.ofUnitInterval(100_000L),
        Quantity.ofUnits(10_000L),
        RatePpm.ofUnitInterval(100_000L));
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
