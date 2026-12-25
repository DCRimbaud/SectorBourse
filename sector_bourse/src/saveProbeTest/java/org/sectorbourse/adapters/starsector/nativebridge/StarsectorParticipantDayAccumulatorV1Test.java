/*
 * 职责：验证 ABI93 生成 typed 请求、下一日状态还原、溢出诊断和畸形结果拒绝。
 * 边界：只使用确定性纯值请求与假 typed 响应，不加载 DLL、不读取游戏或正式存档。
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
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationEntryV1;
import org.sectorbourse.contracts.participant.ParticipantDayAccumulationRequestV1;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantTickObservationV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp093AccumulateParticipantDayRequestV1T;
import sxb.protocol.SxbOp093AccumulateParticipantDayResultV1T;
import sxb.protocol.SxbParticipantDayAccumulatorStateViewV1T;

class StarsectorParticipantDayAccumulatorV1Test {
  @Test
  void serializesRawDayAndRestoresAccumulatedState() {
    AtomicReference<SxbOp093AccumulateParticipantDayRequestV1T> captured =
        new AtomicReference<SxbOp093AccumulateParticipantDayRequestV1T>();
    StarsectorParticipantDayAccumulatorV1 port =
        new StarsectorParticipantDayAccumulatorV1(
            request -> {
              captured.set(request);
              return projectedResponse();
            });

    ParticipantFlowStateV1 result = port.accumulate(request());

    assertEquals("stock-001", captured.get().getOpening().getInstrumentId());
    assertEquals("participant-flow-v1", captured.get().getPolicy().getParticipantModelVersion());
    assertEquals(2, captured.get().getEntries().length);
    assertTrue(captured.get().getEntries()[0].getHasEventPressureDeltaBps());
    assertEquals(10_000L, captured.get().getEntries()[0].getEventPressureDeltaBps());
    assertEquals(-30_000L, captured.get().getEntries()[1].getEventPressureDeltaBps());
    assertEquals(600_000L, captured.get().getEntries()[0].getAttentionPpm());
    assertEquals(610_000L, captured.get().getEntries()[1].getAttentionPpm());
    assertEquals(12_000L, captured.get().getEntries()[0].getInstitutionFlowPpm());
    assertEquals(-12_000L, captured.get().getEntries()[1].getInstitutionFlowPpm());
    assertEquals(-4_000L, captured.get().getEntries()[0].getFactionFlowPpm());
    assertEquals(4_000L, captured.get().getEntries()[1].getFactionFlowPpm());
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
    assertEquals(93, LiveOperation.ACCUMULATE_PARTICIPANT_DAY);
  }

  @Test
  void propagatesOverflowAndRejectsBrokenTypedResults() {
    ResponseEnvelopeV1T overflowResponse =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.ACCUMULATE_PARTICIPANT_DAY,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp093AccumulateParticipantDayResultV1T());
    overflowResponse.setDiagnosticCode("SXB-PARTICIPANT-DAY-OVERFLOW");
    ArithmeticException overflow =
        assertThrows(
            ArithmeticException.class,
            () -> StarsectorParticipantDayAccumulatorV1.mapResponse(overflowResponse));
    assertEquals("SXB-PARTICIPANT-DAY-OVERFLOW", overflow.getMessage());

    ResponseEnvelopeV1T missingState =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.ACCUMULATE_PARTICIPANT_DAY,
            LiveStatus.ACCUMULATED,
            null,
            new SxbOp093AccumulateParticipantDayResultV1T());
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorParticipantDayAccumulatorV1.mapResponse(missingState));

    ResponseEnvelopeV1T invalidRange = projectedResponse();
    invalidRange
        .getResult()
        .asSxbOp093AccumulateParticipantDayResultV1()
        .getState()
        .setRetailAttentionPpm(1_000_001L);
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorParticipantDayAccumulatorV1.mapResponse(invalidRange));
  }

  private static ParticipantDayAccumulationRequestV1 request() {
    ParticipantFlowStateV1 opening = state();
    ParticipantFlowPolicyV1 policy = policy();
    List<ParticipantDayAccumulationEntryV1> entries =
        new ArrayList<ParticipantDayAccumulationEntryV1>(2);
    entries.add(entry(opening, 0L, Optional.of(event("event-zero", 0L, 10_000L, 0L))));
    entries.add(entry(opening, 1L, Optional.of(event("event-one", 1L, -30_000L, 0L))));
    return ParticipantDayAccumulationRequestV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        opening,
        policy,
        entries);
  }

  private static ParticipantDayAccumulationEntryV1 entry(
      ParticipantFlowStateV1 state, long tick, Optional<ParticipantEventInputV1> event) {
    ParticipantOpenInput open = open();
    ParticipantTickObservationV1 observation =
        ParticipantTickObservationV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            state.instrumentId(),
            state.dayId(),
            tick,
            state.sourceGeneration(),
            RatePpm.ofPpm(tick == 0L ? 15_000L : -15_000L),
            RatePpm.ofPpm(tick == 0L ? 12_000L : -12_000L),
            RatePpm.ofPpm(tick == 0L ? -4_000L : 4_000L),
            open.retailParticipationPpm(),
            open.institutionParticipationPpm(),
            open.factionParticipationPpm(),
            open.borrowSupplyHintUnits(),
            RateBps.ofMinorUnits(tick == 0L ? 2_000L : -2_000L),
            RatePpm.ofUnitInterval(600_000L + tick * 10_000L),
            RatePpm.ofUnitInterval(90_000L + tick * 5_000L),
            open.dataQuality(),
            repeat('a'));
    return ParticipantDayAccumulationEntryV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        observation,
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
    return ParticipantOpenInput.fromAuthoritativeFields(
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
        DataQuality.VALID,
        repeat('5'));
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

  private static ResponseEnvelopeV1T projectedResponse() {
    SxbParticipantDayAccumulatorStateViewV1T state = new SxbParticipantDayAccumulatorStateViewV1T();
    state.setInstrumentId("stock-001");
    state.setDayId(1L);
    state.setStateVersion(1L);
    state.setParticipantModelVersion("participant-flow-v1");
    state.setSourceGeneration("0000000001");
    state.setRetailAttentionPpm(600_261L);
    state.setRetailSentimentPpm(475_000L);
    state.setInstitutionValuationGapPpm(-200_000L);
    state.setInstitutionTargetExposurePpm(801_025L);
    state.setInstitutionRebalanceRatePpm(100_000L);
    state.setFactionBudgetUnits(10_000L);
    state.setFactionStrategicTargetPpm(750_043L);
    state.setFactionStrategicPressureBps(15_000L);
    state.setExternalSavingsRatePpm(200_000L);
    state.setExternalWithdrawalRatePpm(50_000L);
    state.setPolicyHash("fb5fdf4424dcfec7bfab90902f0ef245d4cfac3b85a84dd9663b6c246d670b0a");
    SxbOp093AccumulateParticipantDayResultV1T result =
        new SxbOp093AccumulateParticipantDayResultV1T();
    result.setState(state);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.ACCUMULATE_PARTICIPANT_DAY, LiveStatus.ACCUMULATED, null, result);
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
