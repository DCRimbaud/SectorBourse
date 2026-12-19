/*
 * 职责：验证 ABI93 请求字段、下一日状态还原、溢出诊断和畸形响应拒绝。
 * 边界：只使用确定性纯值请求与假原生响应，不加载 DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationEntryV1;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationRequestV1;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowProjectionV1;
import org.sectorbourse.contracts.participant.ParticipantFlowRequestV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.testfixtures.TestParticipantFlowCalculatorV1;

class StarsectorParticipantDayAccumulatorV1Test {
  private static final TestParticipantFlowCalculatorV1 ENGINE =
      TestParticipantFlowCalculatorV1.INSTANCE;

  @Test
  void serializesRawDayAndRestoresAccumulatedState() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorParticipantDayAccumulatorV1 port =
        new StarsectorParticipantDayAccumulatorV1(
            request -> {
              captured.set(request);
              return projectedResponse();
            });

    ParticipantFlowStateV1 result = port.accumulate(request());

    assertTrue(captured.get().contains("\"instrumentId\":\"stock-001\""));
    assertTrue(captured.get().contains("\"participantModelVersion\":\"participant-flow-v1\""));
    assertTrue(captured.get().contains("\"eventPressureDeltaBps\":10000"));
    assertTrue(captured.get().contains("\"eventPressureDeltaBps\":-30000"));
    assertEquals(1L, result.dayId());
    assertEquals(1L, result.stateVersion());
    assertEquals(600_261L, result.retailAttentionPpm().ppm());
    assertEquals(475_000L, result.retailSentimentPpm().ppm());
    assertEquals(801_025L, result.institutionTargetExposurePpm().ppm());
    assertEquals(750_043L, result.factionStrategicTargetPpm().ppm());
    assertEquals(15_000L, result.factionStrategicPressureBps().minorUnits());
    assertEquals(
        "fb5fdf4424dcfec7bfab90902f0ef245d4cfac3b85a84dd9663b6c246d670b0a",
        result.lastPolicyHash());
    assertEquals(93, SectorBourseNativeBridge.LIVE_OPERATION_ACCUMULATE_PARTICIPANT_DAY);
  }

  @Test
  void propagatesOverflowAndRejectsMalformedResponses() {
    ArithmeticException overflow =
        assertThrows(
            ArithmeticException.class,
            () ->
                StarsectorParticipantDayAccumulatorV1.parseResponse(
                    "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                        + "\"diagnosticCode\":\"SXB-PARTICIPANT-DAY-OVERFLOW\","
                        + "\"state\":null}"));
    assertEquals("SXB-PARTICIPANT-DAY-OVERFLOW", overflow.getMessage());
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorParticipantDayAccumulatorV1.parseResponse(
                projectedResponse().replace("\"state\":", "\"extra\":true,\"state\":")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorParticipantDayAccumulatorV1.parseResponse(
                projectedResponse().replace("\"dayId\":1", "\"dayId\":\"1\"")));
  }

  private static ParticipantDayAccumulationRequestV1 request() {
    ParticipantFlowStateV1 opening = state();
    ParticipantFlowPolicyV1 policy = policy();
    List<ParticipantDayAccumulationEntryV1> entries =
        new ArrayList<ParticipantDayAccumulationEntryV1>(2);
    entries.add(entry(opening, policy, 0L, Optional.of(event("event-zero", 0L, 10_000L, 0L))));
    entries.add(entry(opening, policy, 1L, Optional.of(event("event-one", 1L, -30_000L, 0L))));
    return ParticipantDayAccumulationRequestV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        opening,
        policy,
        entries);
  }

  private static ParticipantDayAccumulationEntryV1 entry(
      ParticipantFlowStateV1 state,
      ParticipantFlowPolicyV1 policy,
      long tick,
      Optional<ParticipantEventInputV1> event) {
    ParticipantFlowRequestV1 request =
        ParticipantFlowRequestV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            "tick-input-" + tick,
            open(),
            state,
            policy,
            event,
            repeat('5'),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            repeat('6'),
            Quantity.ofUnits(1_000_000L),
            tick);
    ParticipantFlowProjectionV1 projection = ENGINE.project(request);
    return ParticipantDayAccumulationEntryV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        projection.observation(),
        event);
  }

  private static ParticipantEventInputV1 event(
      String eventId, long tick, long pressureBps, long attentionDeltaPpm) {
    return ParticipantEventInputV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        eventId,
        "stock-001",
        0L,
        tick,
        RatePpm.ofPpm(attentionDeltaPpm),
        RateBps.ofMinorUnits(pressureBps),
        RatePpm.ofUnitInterval(500_000L),
        RatePpm.ofUnitInterval(100_000L));
  }

  private static ParticipantOpenInput open() {
    return ParticipantOpenInput.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        "open-001",
        "stock-001",
        repeat('1'),
        0L,
        "0000000001",
        42L,
        repeat('2'),
        1L,
        1L,
        repeat('3'),
        Optional.empty(),
        repeat('4'),
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        RatePpm.ofPpm(25_000L),
        RatePpm.ofPpm(-10_000L),
        RatePpm.ofPpm(5_000L),
        RatePpm.ofUnitInterval(300_000L),
        RatePpm.ofUnitInterval(400_000L),
        RatePpm.ofUnitInterval(100_000L),
        RateBps.ofMinorUnits(5_000L),
        RatePpm.ofUnitInterval(600_000L),
        RatePpm.ofUnitInterval(120_000L),
        Quantity.ofUnits(2_000L),
        DataQuality.VALID);
  }

  private static ParticipantFlowStateV1 state() {
    ParticipantFlowPolicyV1 policy = policy();
    return ParticipantFlowStateV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "stock-001",
        0L,
        0L,
        policy.modelVersion(),
        "0000000001",
        RatePpm.ofUnitInterval(600_000L),
        RatePpm.ofPpm(400_000L),
        RatePpm.ofPpm(-200_000L),
        RatePpm.ofUnitInterval(800_000L),
        RatePpm.ofUnitInterval(100_000L),
        Quantity.ofUnits(10_000L),
        RatePpm.ofUnitInterval(750_000L),
        RateBps.ofMinorUnits(25_000L),
        RatePpm.ofUnitInterval(200_000L),
        RatePpm.ofUnitInterval(50_000L),
        policy.policyHash());
  }

  private static ParticipantFlowPolicyV1 policy() {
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
        RatePpm.ofUnitInterval(500_000L));
  }

  private static String projectedResponse() {
    return "{\"schemaVersion\":1,\"status\":\"ACCUMULATED\",\"diagnosticCode\":null,"
        + "\"state\":{\"instrumentId\":\"stock-001\",\"dayId\":1,\"stateVersion\":1,"
        + "\"participantModelVersion\":\"participant-flow-v1\","
        + "\"sourceGeneration\":\"0000000001\",\"retailAttentionPpm\":600261,"
        + "\"retailSentimentPpm\":475000,\"institutionValuationGapPpm\":-200000,"
        + "\"institutionTargetExposurePpm\":801025,"
        + "\"institutionRebalanceRatePpm\":100000,\"factionBudgetUnits\":10000,"
        + "\"factionStrategicTargetPpm\":750043,"
        + "\"factionStrategicPressureBps\":15000,\"externalSavingsRatePpm\":200000,"
        + "\"externalWithdrawalRatePpm\":50000,"
        + "\"policyHash\":\"fb5fdf4424dcfec7bfab90902f0ef245d4cfac3b85a84dd9663b6c246d670b0a\"}}";
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
