/*
 * 测试职责：验证 ABI137 typed 请求、二进制上下文载荷、冻结边界重建、错误映射和失败关闭。
 * 边界：只使用生成 DTO、内存领域值和测试二进制编解码器，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.modules.participant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.flatbuffers.FlatBufferBuilder;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.ParticipantLiquidityInput;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ConflictAdaptationPolicyV1;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.ParticipantClassV1;
import org.sectorbourse.contracts.participant.ParticipantCoverageV1;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.ParticipantTickObservationV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.testfixtures.ParticipantTestContextWireFactoryV1;
import org.sectorbourse.testfixtures.TestConflictAdaptationEngineV1;
import org.sectorbourse.testfixtures.TestParticipantMarketDayPlanPortV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.OperationResultHigh;
import sxb.protocol.OperationResultHighUnion;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp137BootstrapParticipantMarketDayRequestV1T;
import sxb.protocol.SxbOp137BootstrapParticipantMarketDayResultV1T;
import sxb.protocol.SxbParticipantMarketBootstrapBootstrapResultViewV1T;
import sxb.protocol.SxbParticipantMarketBootstrapConflictStateViewV1T;
import sxb.protocol.SxbParticipantMarketBootstrapDayPlanViewV1T;
import sxb.protocol.SxbParticipantMarketBootstrapEventViewV1T;
import sxb.protocol.SxbParticipantMarketBootstrapFlowMetricsViewV1T;
import sxb.protocol.SxbParticipantMarketBootstrapFlowPolicyViewV1T;
import sxb.protocol.SxbParticipantMarketBootstrapSignalRequestV1T;
import sxb.protocol.SxbParticipantMarketBootstrapSignalViewV1T;
import sxb.protocol.SxbParticipantMarketContextViewV1;
import sxb.protocol.SxbParticipantMarketContextViewV1T;

class ParticipantMarketBootstrapServiceV1Test {
  private static final String GENERATION_ID = "0000000001";
  private static final String INSTRUMENT_ID = "equity:a";
  private static final String INSTRUMENT_SPEC_HASH = repeat('a');
  private static final String MARKET_OPEN_BASE_HASH = repeat('b');
  private static final List<ParticipantClassV1> COVERED_CLASSES =
      Arrays.asList(
          ParticipantClassV1.RETAIL,
          ParticipantClassV1.INSTITUTION,
          ParticipantClassV1.FACTION_FUND);

  @Test
  void mapsTypedRequestAndReconstructsProjectedResponse() {
    PublicMarketSignalBatchV1 batch = batch("event-a", -1_000_000L);
    ParticipantMarketContextV1 context = context(10L, Optional.empty(), batch.signals());
    ParticipantEventInputV1 event = event(10L);
    AtomicReference<SxbOp137BootstrapParticipantMarketDayRequestV1T> captured =
        new AtomicReference<SxbOp137BootstrapParticipantMarketDayRequestV1T>();
    ParticipantMarketBootstrapServiceV1 service =
        new ParticipantMarketBootstrapServiceV1(
            request -> {
              captured.set(request);
              return projectedResponse(context, event, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
            });

    ParticipantMarketBootstrapServiceV1.ResultV1 result =
        service.create(
            GENERATION_ID,
            INSTRUMENT_ID,
            10L,
            42L,
            10_000_000L,
            1_000_000L,
            INSTRUMENT_SPEC_HASH,
            MARKET_OPEN_BASE_HASH,
            Optional.empty(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            Optional.of(batch),
            Optional.empty());

    SxbOp137BootstrapParticipantMarketDayRequestV1T request = captured.get();
    assertEquals(GENERATION_ID, request.getGenerationId());
    assertEquals(INSTRUMENT_ID, request.getInstrumentId());
    assertEquals(10L, request.getDayId());
    assertEquals(42L, request.getSeed());
    assertEquals(10_000_000L, request.getSharesOutstandingUnits());
    assertEquals(1_000_000L, request.getSyntheticActivityUnits());
    assertEquals(INSTRUMENT_SPEC_HASH, request.getInstrumentSpecHash());
    assertEquals(MARKET_OPEN_BASE_HASH, request.getMarketOpenBaseHash());
    assertTrue(request.getHasPreviousDaySummaryHash());
    assertTrue(request.getPreviousDaySummaryHashIsNull());
    assertEquals(
        MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH, request.getPreviousLiquiditySnapshotHash());
    assertTrue(request.getHasSignalBatch());
    assertFalse(request.getSignalBatchIsNull());
    assertEquals(INSTRUMENT_ID, request.getSignalBatch().getInstrumentId());
    assertEquals(batch.batchHash(), request.getSignalBatch().getBatchHash());
    SxbParticipantMarketBootstrapSignalRequestV1T signal = request.getSignalBatch().getSignals()[0];
    assertEquals("COMMODITY_DEFICIT", signal.getKind());
    assertEquals("event-a", signal.getSourceId());
    assertEquals(800_000L, signal.getSourceWeightPpm());
    assertTrue(signal.getHasCapacityLossPpm());
    assertTrue(signal.getCapacityLossPpmIsNull());
    assertTrue(request.getHasPreviousContextPayload());
    assertTrue(request.getPreviousContextPayloadIsNull());

    assertTrue(result.eventInput().isPresent());
    assertEquals(-800_000L, result.eventInput().get().pressureDeltaBps().minorUnits());
    assertEquals(-184L, result.projection().observation().flowPressureBps().minorUnits());
    assertEquals(context.contextHash(), result.context().contextHash());
    assertEquals(1, result.context().sourceSignals().size());
    assertEquals(context.canonicalPayload(), result.context().canonicalPayload());
  }

  @Test
  void sendsPreviousContextAsVersionedBinaryPayload() {
    ParticipantMarketContextV1 previous =
        context(10L, Optional.empty(), Collections.<PublicMarketSignalV1>emptyList());
    ParticipantMarketContextV1 next =
        context(
            11L,
            Optional.of(previous.contextHash()),
            Collections.<PublicMarketSignalV1>emptyList());
    String previousLiquidity = repeat('c');
    AtomicReference<SxbOp137BootstrapParticipantMarketDayRequestV1T> captured =
        new AtomicReference<SxbOp137BootstrapParticipantMarketDayRequestV1T>();
    ParticipantMarketBootstrapServiceV1 service =
        new ParticipantMarketBootstrapServiceV1(
            request -> {
              captured.set(request);
              return projectedResponse(next, null, previousLiquidity);
            });

    ParticipantMarketBootstrapServiceV1.ResultV1 result =
        service.create(
            GENERATION_ID,
            INSTRUMENT_ID,
            11L,
            42L,
            10_000_000L,
            1_000_000L,
            INSTRUMENT_SPEC_HASH,
            MARKET_OPEN_BASE_HASH,
            Optional.of(previous.contextHash()),
            previousLiquidity,
            Optional.<PublicMarketSignalBatchV1>empty(),
            Optional.of(previous));

    SxbOp137BootstrapParticipantMarketDayRequestV1T request = captured.get();
    assertTrue(request.getHasPreviousDaySummaryHash());
    assertFalse(request.getPreviousDaySummaryHashIsNull());
    assertEquals(previous.contextHash(), request.getPreviousDaySummaryHash());
    assertTrue(request.getHasPreviousContextPayload());
    assertFalse(request.getPreviousContextPayloadIsNull());
    assertEquals(previous.canonicalPayload(), request.getPreviousContextPayload());
    assertFalse(request.getHasPreviousContext());
    assertEquals(next.contextHash(), result.context().contextHash());
    assertTrue(result.openInput().previousDaySummaryHash().isPresent());
    assertEquals(previous.contextHash(), result.openInput().previousDaySummaryHash().get());
  }

  @Test
  void rejectsDuplicateOrUnsortedTypedSignals() {
    ParticipantMarketContextV1 context =
        context(10L, Optional.empty(), batch("event-a", -1_000_000L).signals());
    sxb.protocol.SxbParticipantMarketContextViewV1T typed =
        ParticipantTestContextWireFactoryV1.toTyped(context);
    sxb.protocol.SxbParticipantMarketContextSignalViewV1T[] original = typed.getSourceSignals();
    sxb.protocol.SxbParticipantMarketContextSignalViewV1T[] duplicate =
        new sxb.protocol.SxbParticipantMarketContextSignalViewV1T[2];
    duplicate[0] = original[0];
    duplicate[1] = original[0];
    typed.setSourceSignals(duplicate);
    assertThrows(
        IllegalArgumentException.class,
        () -> ParticipantMarketContextTypedMappingV1.fromTyped(typed));
  }

  @Test
  void typedParticipantContextRoundTripsThroughFlatBuffers() {
    ParticipantMarketContextV1 context =
        context(10L, Optional.empty(), batch("event-a", -1_000_000L).signals());
    SxbParticipantMarketContextViewV1T typed = ParticipantTestContextWireFactoryV1.toTyped(context);
    FlatBufferBuilder builder = new FlatBufferBuilder(512);
    int offset = SxbParticipantMarketContextViewV1.pack(builder, typed);
    builder.finish(offset);
    SxbParticipantMarketContextViewV1T unpacked =
        SxbParticipantMarketContextViewV1.getRootAsSxbParticipantMarketContextViewV1(
                ByteBuffer.wrap(builder.sizedByteArray()))
            .unpack();
    assertEquals(context, ParticipantMarketContextTypedMappingV1.fromTyped(unpacked));
  }

  @Test
  void mapsStableDiagnosticsAndFailsClosedOnMalformedResponses() {
    assertFailure("SXB-PARTICIPANT-BOOTSTRAP-QUANTITIES", IllegalArgumentException.class);
    assertFailure("SXB-PARTICIPANT-DAY-OVERFLOW", ArithmeticException.class);
    assertFailure("SXB-PARTICIPANT-BOOTSTRAP-REQUEST", IllegalStateException.class);
    assertFailure("SXB-UNKNOWN-DIAGNOSTIC", IllegalStateException.class);

    ParticipantMarketContextV1 context =
        context(10L, Optional.empty(), Collections.<PublicMarketSignalV1>emptyList());
    ResponseEnvelopeV1T valid =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    ResponseEnvelopeV1T schemaMismatch =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    schemaMismatch.setSchemaVersion(2L);
    ResponseEnvelopeV1T wrongOperation =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    wrongOperation.setOperation(LiveOperation.RESOLVE_DIAGNOSTICS);
    ResponseEnvelopeV1T wrongStatus =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    wrongStatus.setStatus(LiveStatus.ERROR);
    ResponseEnvelopeV1T wrongKind =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(wrongKind).getResult().setKind("OTHER");
    ResponseEnvelopeV1T missingPlan =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(missingPlan).getResult().setPlan(null);
    ResponseEnvelopeV1T missingMetrics =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(missingMetrics).getResult().setFlowMetrics(null);
    ResponseEnvelopeV1T tamperedState =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(tamperedState).getResult().setStateHash(repeat('0'));
    ResponseEnvelopeV1T tamperedOpen =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(tamperedOpen).getResult().setOpenInputHash(repeat('1'));
    ResponseEnvelopeV1T tamperedCoverage =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(tamperedCoverage).getResult().setCoverageHash(repeat('2'));
    ResponseEnvelopeV1T tamperedObservation =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(tamperedObservation).getResult().setObservationHash(repeat('3'));
    ResponseEnvelopeV1T tamperedConflict =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(tamperedConflict).getResult().setConflictStateHash(repeat('5'));
    ResponseEnvelopeV1T tamperedContextHash =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(tamperedContextHash).getResult().setContextHash(repeat('6'));
    ResponseEnvelopeV1T tamperedPayload =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(tamperedPayload).getResult().setContextPayload("SXB-PMC-1:AA==");
    ResponseEnvelopeV1T missingContext =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(missingContext).getResult().setContext(null);
    ResponseEnvelopeV1T tamperedTypedContextHash =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(tamperedTypedContextHash).getResult().getContext().setContextHash(repeat('8'));
    ResponseEnvelopeV1T tamperedTypedOpenHash =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(tamperedTypedOpenHash)
        .getResult()
        .getContext()
        .getOpenInput()
        .setInputHash(repeat('9'));
    ResponseEnvelopeV1T wrongEventHash =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(wrongEventHash).getResult().setEventInputHash(repeat('7'));
    ResponseEnvelopeV1T missingDiagnostic = invalidEnvelope("");
    ResponseEnvelopeV1T[] malformed = {
      null,
      new ResponseEnvelopeV1T(),
      schemaMismatch,
      wrongOperation,
      wrongStatus,
      wrongKind,
      missingPlan,
      missingMetrics,
      tamperedState,
      tamperedOpen,
      tamperedCoverage,
      tamperedObservation,
      tamperedConflict,
      tamperedContextHash,
      tamperedPayload,
      missingContext,
      tamperedTypedContextHash,
      tamperedTypedOpenHash,
      wrongEventHash,
      missingDiagnostic
    };
    for (ResponseEnvelopeV1T response : malformed) {
      ParticipantMarketBootstrapServiceV1 service =
          new ParticipantMarketBootstrapServiceV1(request -> response);
      assertThrows(
          IllegalStateException.class,
          () ->
              service.create(
                  GENERATION_ID,
                  INSTRUMENT_ID,
                  10L,
                  42L,
                  10_000_000L,
                  1_000_000L,
                  INSTRUMENT_SPEC_HASH,
                  MARKET_OPEN_BASE_HASH,
                  Optional.empty(),
                  MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                  Optional.<PublicMarketSignalBatchV1>empty(),
                  Optional.<ParticipantMarketContextV1>empty()));
    }
    ResponseEnvelopeV1T authoritativeLiquidityHash =
        projectedResponse(context, null, MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH);
    payload(authoritativeLiquidityHash).getResult().setLiquidityInputHash(repeat('4'));
    ParticipantMarketBootstrapServiceV1.ResultV1 mapped =
        new ParticipantMarketBootstrapServiceV1(request -> authoritativeLiquidityHash)
            .create(
                GENERATION_ID,
                INSTRUMENT_ID,
                10L,
                42L,
                10_000_000L,
                1_000_000L,
                INSTRUMENT_SPEC_HASH,
                MARKET_OPEN_BASE_HASH,
                Optional.empty(),
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                Optional.<PublicMarketSignalBatchV1>empty(),
                Optional.<ParticipantMarketContextV1>empty());
    assertEquals(repeat('4'), mapped.liquidityInput().inputHash());
    ParticipantMarketBootstrapServiceV1 linkage =
        new ParticipantMarketBootstrapServiceV1(
            request -> {
              throw new LinkageError("native unavailable");
            });
    assertThrows(
        IllegalStateException.class,
        () ->
            linkage.create(
                GENERATION_ID,
                INSTRUMENT_ID,
                10L,
                42L,
                10_000_000L,
                1_000_000L,
                INSTRUMENT_SPEC_HASH,
                MARKET_OPEN_BASE_HASH,
                Optional.empty(),
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                Optional.<PublicMarketSignalBatchV1>empty(),
                Optional.<ParticipantMarketContextV1>empty()));
    assertThrows(NullPointerException.class, () -> new ParticipantMarketBootstrapServiceV1(null));
    assertThrows(
        NullPointerException.class, () -> ParticipantMarketBootstrapTransportV1.bind(null));
  }

  private static void assertFailure(
      String diagnosticCode, Class<? extends RuntimeException> expected) {
    ParticipantMarketBootstrapServiceV1 service =
        new ParticipantMarketBootstrapServiceV1(request -> invalidEnvelope(diagnosticCode));
    assertThrows(
        expected,
        () ->
            service.create(
                GENERATION_ID,
                INSTRUMENT_ID,
                10L,
                42L,
                10_000_000L,
                1_000_000L,
                INSTRUMENT_SPEC_HASH,
                MARKET_OPEN_BASE_HASH,
                Optional.empty(),
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                Optional.<PublicMarketSignalBatchV1>empty(),
                Optional.<ParticipantMarketContextV1>empty()));
  }

  private static ResponseEnvelopeV1T invalidEnvelope(String diagnosticCode) {
    ResponseEnvelopeV1T response = new ResponseEnvelopeV1T();
    response.setSchemaVersion(1L);
    response.setOperation(LiveOperation.BOOTSTRAP_PARTICIPANT_MARKET_DAY);
    response.setStatus(LiveStatus.INVALID_INPUT);
    response.setDiagnosticCode(diagnosticCode);
    return response;
  }

  private static ParticipantMarketContextV1 context(
      long dayId, Optional<String> priorSummary, List<PublicMarketSignalV1> signals) {
    ParticipantFlowPolicyV1 policy =
        TestParticipantMarketDayPlanPortV1.INSTANCE.currentDefaultPolicy();
    ParticipantFlowStateV1 state =
        ParticipantFlowStateV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            INSTRUMENT_ID,
            dayId,
            1L,
            policy.modelVersion(),
            GENERATION_ID,
            RatePpm.ofUnitInterval(0L),
            RatePpm.ofPpm(0L),
            RatePpm.ofPpm(0L),
            RatePpm.ofUnitInterval(500_000L),
            RatePpm.ofUnitInterval(100_000L),
            Quantity.ofUnits(100_000L),
            RatePpm.ofUnitInterval(500_000L),
            RateBps.ofMinorUnits(0L),
            RatePpm.ofUnitInterval(0L),
            RatePpm.ofUnitInterval(0L),
            policy.policyHash());
    ParticipantOpenInput open =
        ParticipantOpenInput.fromAuthoritativeFields(
            MarketSchemaVersions.SCHEMA_VERSION,
            "test-open",
            INSTRUMENT_ID,
            INSTRUMENT_SPEC_HASH,
            dayId,
            GENERATION_ID,
            42L,
            policy.policyHash(),
            policy.participantPolicyVersion(),
            1L,
            state.stateHash(),
            priorSummary,
            MARKET_OPEN_BASE_HASH,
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
            DataQuality.VALID,
            repeat('f'));
    ConflictAdaptationStateV1 conflict =
        TestConflictAdaptationEngineV1.INSTANCE.initialize(
            ConflictAdaptationPolicyV1.currentDefault(), INSTRUMENT_ID, dayId, signals);
    ParticipantMarketContextV1 provisional =
        ParticipantMarketContextV1.fromRustProjection(
            open, state, policy, conflict, signals, repeat('0'), "SXB-PMC-1:AA==");
    String payload =
        org.sectorbourse.contracts.participant.ParticipantMarketContextCodecV1.encode(provisional);
    String contextHash =
        org.sectorbourse.contracts.participant.ParticipantMarketContextHashVerifier.recompute(
            provisional);
    return ParticipantMarketContextV1.fromRustProjection(
        open, state, policy, conflict, signals, contextHash, payload);
  }

  private static ParticipantEventInputV1 event(long dayId) {
    return ParticipantEventInputV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "event-1",
        INSTRUMENT_ID,
        dayId,
        0L,
        RatePpm.ofPpm(24_000L),
        RateBps.ofMinorUnits(-800_000L),
        RatePpm.ofUnitInterval(250_000L),
        RatePpm.ofUnitInterval(50_000L));
  }

  private static ResponseEnvelopeV1T projectedResponse(
      ParticipantMarketContextV1 context,
      ParticipantEventInputV1 event,
      String previousLiquiditySnapshotHash) {
    ParticipantOpenInput open = context.openInput();
    ParticipantFlowStateV1 state = context.flowState();
    ParticipantFlowPolicyV1 policy = context.flowPolicy();
    ConflictAdaptationStateV1 conflict = context.conflictState();
    int eventCount = event == null ? 0 : 1;
    ParticipantCoverageV1 coverage =
        ParticipantCoverageV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            "coverage-1",
            INSTRUMENT_ID,
            open.dayId(),
            0L,
            GENERATION_ID,
            COVERED_CLASSES,
            eventCount,
            DataQuality.VALID);
    ParticipantTickObservationV1 observation =
        ParticipantTickObservationV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            INSTRUMENT_ID,
            open.dayId(),
            0L,
            GENERATION_ID,
            RatePpm.ofPpm(0L),
            RatePpm.ofPpm(0L),
            RatePpm.ofPpm(0L),
            RatePpm.ofUnitInterval(300_000L),
            RatePpm.ofUnitInterval(400_000L),
            RatePpm.ofUnitInterval(100_000L),
            open.borrowSupplyHintUnits(),
            RateBps.ofMinorUnits(-184L),
            RatePpm.ofUnitInterval(100_000L),
            RatePpm.ofUnitInterval(100_000L),
            DataQuality.VALID,
            coverage.coverageHash());
    ParticipantLiquidityInput liquidity =
        ParticipantLiquidityInput.fromAuthoritativeFields(
            MarketSchemaVersions.SCHEMA_VERSION,
            "tick-1",
            open.inputId(),
            open.inputHash(),
            INSTRUMENT_ID,
            open.dayId(),
            0L,
            GENERATION_ID,
            open.seed(),
            open.configHash(),
            policy.participantPolicyVersion(),
            open.instrumentStateVersion(),
            state.stateHash(),
            open.marketOpenBaseSnapshotHash(),
            previousLiquiditySnapshotHash,
            open.marketOpenBaseSnapshotHash(),
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            observation.retailFlowPpm(),
            observation.institutionFlowPpm(),
            observation.factionFlowPpm(),
            observation.retailParticipationPpm(),
            observation.institutionParticipationPpm(),
            observation.factionParticipationPpm(),
            observation.borrowSupplyHintUnits(),
            observation.flowPressureBps(),
            observation.attentionPpm(),
            observation.liquidityStressPpm(),
            observation.dataQuality(),
            repeat('9'));

    SxbParticipantMarketBootstrapBootstrapResultViewV1T view =
        new SxbParticipantMarketBootstrapBootstrapResultViewV1T();
    view.setKind("PARTICIPANT_MARKET_BOOTSTRAP");
    view.setFlowPolicy(policyView(policy));
    view.setPlan(planView(open, state, policy));
    view.setEvent(event == null ? null : eventView(event));
    view.setFlowMetrics(metricsView(coverage, eventCount));
    view.setConflictState(conflictView(conflict));
    SxbParticipantMarketBootstrapSignalViewV1T[] signals =
        new SxbParticipantMarketBootstrapSignalViewV1T[context.sourceSignals().size()];
    for (int index = 0; index < signals.length; index++) {
      signals[index] = signalView(context.sourceSignals().get(index));
    }
    view.setSourceSignals(signals);
    view.setStateHash(state.stateHash());
    view.setOpenInputHash(open.inputHash());
    view.setEventInputHash(event == null ? null : event.inputHash());
    view.setCoverageHash(coverage.coverageHash());
    view.setObservationHash(observation.observationHash());
    view.setLiquidityInputHash(liquidity.inputHash());
    view.setConflictStateHash(conflict.stateHash());
    view.setContextHash(context.contextHash());
    view.setContextPayload(context.canonicalPayload());
    view.setContext(ParticipantTestContextWireFactoryV1.toTyped(context));
    SxbOp137BootstrapParticipantMarketDayResultV1T payload =
        new SxbOp137BootstrapParticipantMarketDayResultV1T();
    payload.setResult(view);
    OperationResultHighUnion union = new OperationResultHighUnion();
    union.setType(OperationResultHigh.SxbOp137BootstrapParticipantMarketDayResultV1);
    union.setValue(payload);
    ResponseEnvelopeV1T response = new ResponseEnvelopeV1T();
    response.setSchemaVersion(1L);
    response.setOperation(LiveOperation.BOOTSTRAP_PARTICIPANT_MARKET_DAY);
    response.setStatus(LiveStatus.PROJECTED);
    response.setHighResult(union);
    return response;
  }

  private static SxbParticipantMarketBootstrapFlowPolicyViewV1T policyView(
      ParticipantFlowPolicyV1 policy) {
    SxbParticipantMarketBootstrapFlowPolicyViewV1T view =
        new SxbParticipantMarketBootstrapFlowPolicyViewV1T();
    view.setSchemaVersion(policy.schemaVersion());
    view.setCanonicalEncodingVersion(policy.canonicalEncodingVersion());
    view.setParticipantPolicyVersion(policy.participantPolicyVersion());
    view.setModelVersion(policy.modelVersion());
    view.setRetailSentimentWeightPpm(policy.retailSentimentWeightPpm().ppm());
    view.setInstitutionRebalanceWeightPpm(policy.institutionRebalanceWeightPpm().ppm());
    view.setFactionActivationWeightPpm(policy.factionActivationWeightPpm().ppm());
    view.setRetailPressureWeightBps(policy.retailPressureWeightBps().minorUnits());
    view.setInstitutionPressureWeightBps(policy.institutionPressureWeightBps().minorUnits());
    view.setFactionPressureWeightBps(policy.factionPressureWeightBps().minorUnits());
    view.setPressureCapBps(policy.pressureCapBps().minorUnits());
    view.setBaseLiquidityStressPpm(policy.baseLiquidityStressPpm().ppm());
    view.setRetailStressWeightPpm(policy.retailStressWeightPpm().ppm());
    view.setInstitutionStressWeightPpm(policy.institutionStressWeightPpm().ppm());
    view.setFactionStressWeightPpm(policy.factionStressWeightPpm().ppm());
    view.setStressCapPpm(policy.stressCapPpm().ppm());
    view.setInstitutionRebalanceRateCapPpm(policy.institutionRebalanceRateCapPpm().ppm());
    view.setFactionBudgetCapUnits(policy.factionBudgetCapUnits().units());
    view.setExternalFlowInfluencePpm(policy.externalFlowInfluencePpm().ppm());
    view.setPolicyHash(policy.policyHash());
    return view;
  }

  private static SxbParticipantMarketBootstrapDayPlanViewV1T planView(
      ParticipantOpenInput open, ParticipantFlowStateV1 state, ParticipantFlowPolicyV1 policy) {
    SxbParticipantMarketBootstrapDayPlanViewV1T view =
        new SxbParticipantMarketBootstrapDayPlanViewV1T();
    view.setStateVersion(state.stateVersion());
    view.setRetailAttentionPpm(state.retailAttentionPpm().ppm());
    view.setRetailSentimentPpm(state.retailSentimentPpm().ppm());
    view.setInstitutionValuationGapPpm(state.institutionValuationGapPpm().ppm());
    view.setInstitutionTargetExposurePpm(state.institutionTargetExposurePpm().ppm());
    view.setInstitutionRebalanceRatePpm(state.institutionRebalanceRatePpm().ppm());
    view.setFactionBudgetUnits(state.factionBudgetUnits().units());
    view.setFactionStrategicTargetPpm(state.factionStrategicTargetPpm().ppm());
    view.setFactionStrategicPressureBps(state.factionStrategicPressureBps().minorUnits());
    view.setExternalSavingsRatePpm(state.externalSavingsRatePpm().ppm());
    view.setExternalWithdrawalRatePpm(state.externalWithdrawalRatePpm().ppm());
    view.setInstrumentStateVersion(open.instrumentStateVersion());
    view.setPriorSummaryHash(open.previousDaySummaryHash().orElse(null));
    view.setOpenInputId(open.inputId());
    view.setTickInputId("tick-1");
    view.setOpenRetailActivityDeltaPpm(open.retailActivityDeltaPpm().ppm());
    view.setOpenInstitutionActivityDeltaPpm(open.institutionActivityDeltaPpm().ppm());
    view.setOpenFactionActivityDeltaPpm(open.factionActivityDeltaPpm().ppm());
    view.setOpenRetailParticipationPpm(open.retailParticipationPpm().ppm());
    view.setOpenInstitutionParticipationPpm(open.institutionParticipationPpm().ppm());
    view.setOpenFactionParticipationPpm(open.factionParticipationPpm().ppm());
    view.setOpenExternalFlowPressureBps(open.externalFlowPressureBps().minorUnits());
    view.setOpenAttentionPpm(open.attentionPpm().ppm());
    view.setOpenLiquidityStressPpm(open.liquidityStressPpm().ppm());
    view.setOpenBorrowSupplyHintUnits(open.borrowSupplyHintUnits().units());
    assertEquals(state.lastPolicyHash(), policy.policyHash());
    return view;
  }

  private static SxbParticipantMarketBootstrapEventViewV1T eventView(
      ParticipantEventInputV1 event) {
    SxbParticipantMarketBootstrapEventViewV1T view =
        new SxbParticipantMarketBootstrapEventViewV1T();
    view.setEventId(event.eventId());
    view.setInstrumentId(event.instrumentId());
    view.setDayId(event.dayId());
    view.setTick(event.tick());
    view.setAttentionDeltaPpm(event.attentionDeltaPpm().ppm());
    view.setPressureDeltaBps(event.pressureDeltaBps().minorUnits());
    view.setFactionActivationPpm(event.factionActivationPpm().ppm());
    view.setLiquidityReductionPpm(event.liquidityReductionPpm().ppm());
    return view;
  }

  private static SxbParticipantMarketBootstrapFlowMetricsViewV1T metricsView(
      ParticipantCoverageV1 coverage, int eventCount) {
    SxbParticipantMarketBootstrapFlowMetricsViewV1T view =
        new SxbParticipantMarketBootstrapFlowMetricsViewV1T();
    view.setRetailFlowPpm(0L);
    view.setInstitutionFlowPpm(0L);
    view.setFactionFlowPpm(0L);
    view.setRetailParticipationPpm(300_000L);
    view.setInstitutionParticipationPpm(400_000L);
    view.setFactionParticipationPpm(100_000L);
    view.setFlowPressureBps(-184L);
    view.setAttentionPpm(100_000L);
    view.setLiquidityStressPpm(100_000L);
    view.setCoverageId(coverage.coverageId());
    view.setEventInputCount(eventCount);
    return view;
  }

  private static SxbParticipantMarketBootstrapConflictStateViewV1T conflictView(
      ConflictAdaptationStateV1 conflict) {
    SxbParticipantMarketBootstrapConflictStateViewV1T view =
        new SxbParticipantMarketBootstrapConflictStateViewV1T();
    view.setInstrumentId(conflict.instrumentId());
    view.setDayId(conflict.dayId());
    view.setStateVersion(conflict.stateVersion());
    view.setPolicyHash(conflict.policyHash());
    view.setWarIntensityPpm(conflict.warIntensityPpm().ppm());
    view.setExpectedWarRiskBps(conflict.expectedWarRiskBps().minorUnits());
    view.setWarAdaptationPpm(conflict.warAdaptationPpm().ppm());
    view.setWarFatiguePpm(conflict.warFatiguePpm().ppm());
    view.setMaterialDamageSurpriseBps(conflict.materialDamageSurpriseBps().minorUnits());
    view.setAppliedDamageSourceHashes(conflict.appliedDamageSourceHashes().toArray(new String[0]));
    return view;
  }

  private static SxbParticipantMarketBootstrapSignalViewV1T signalView(
      PublicMarketSignalV1 signal) {
    SxbParticipantMarketBootstrapSignalViewV1T view =
        new SxbParticipantMarketBootstrapSignalViewV1T();
    view.setKind(signal.kind().name());
    view.setSourceId(signal.sourceId());
    view.setSourceDay(signal.sourceDay());
    view.setMarketId(signal.marketId());
    view.setFactionId(signal.factionId());
    view.setRelatedCommodityId(signal.relatedCommodityId().orElse(null));
    view.setAttentionDeltaPpm(signal.attentionDeltaPpm().ppm());
    view.setPressureDeltaBps(signal.pressureDeltaBps().minorUnits());
    view.setFactionActivationPpm(signal.factionActivationPpm().ppm());
    view.setLiquidityReductionPpm(signal.liquidityReductionPpm().ppm());
    view.setSourceWeightPpm(signal.sourceWeightPpm().ppm());
    setOptionalLong(
        signal.capacityLossPpm().map(RatePpm::ppm),
        view::setHasCapacityLossPpm,
        view::setCapacityLossPpm);
    setOptionalLong(
        signal.outputLossPpm().map(RatePpm::ppm),
        view::setHasOutputLossPpm,
        view::setOutputLossPpm);
    setOptionalLong(
        signal.routeDisruptionPpm().map(RatePpm::ppm),
        view::setHasRouteDisruptionPpm,
        view::setRouteDisruptionPpm);
    setOptionalLong(
        signal.marketAccessLossPpm().map(RatePpm::ppm),
        view::setHasMarketAccessLossPpm,
        view::setMarketAccessLossPpm);
    setOptionalLong(
        signal.expectedDamageBps().map(RateBps::minorUnits),
        view::setHasExpectedDamageBps,
        view::setExpectedDamageBps);
    setOptionalLong(
        signal.warIntensityPpm().map(RatePpm::ppm),
        view::setHasWarIntensityPpm,
        view::setWarIntensityPpm);
    view.setExpiresAfterDays(signal.expiresAfterDays());
    view.setSourceHash(signal.sourceHash());
    return view;
  }

  private static void setOptionalLong(
      Optional<Long> value,
      java.util.function.Consumer<Boolean> setHas,
      java.util.function.LongConsumer setValue) {
    setHas.accept(Boolean.valueOf(value.isPresent()));
    if (value.isPresent()) {
      setValue.accept(value.get().longValue());
    }
  }

  private static SxbOp137BootstrapParticipantMarketDayResultV1T payload(
      ResponseEnvelopeV1T response) {
    return (SxbOp137BootstrapParticipantMarketDayResultV1T) response.getHighResult().getValue();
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
    return new PublicMarketSignalBatchV1(INSTRUMENT_ID, Collections.singletonList(signal));
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
