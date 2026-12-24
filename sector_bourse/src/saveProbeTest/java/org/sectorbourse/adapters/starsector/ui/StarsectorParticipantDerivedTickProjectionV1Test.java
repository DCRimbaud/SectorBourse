/*
 * 测试职责：验证 ABI141 薄适配器对固定派生向量的严格请求编码、响应解析与 DTO 重建。
 * 边界：不启动游戏、不读取正式存档，本地不保留派生公式或第二套计算。
 * 失败语义：协议、溢出、哈希不一致与不可用响应必须按约定空返回或失败关闭。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.testfixtures.ParticipantTestContextFactoryV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp141ProjectParticipantDerivedTickRequestV1T;
import sxb.protocol.SxbOp141ProjectParticipantDerivedTickResultV1T;
import sxb.protocol.SxbParticipantDerivedTickDerivedTickResultViewV1T;
import sxb.protocol.SxbParticipantDerivedTickFlowMetricsViewV1T;

class StarsectorParticipantDerivedTickProjectionV1Test {
  @Test
  void projectsFrozenVectorAndRebuildsEveryClosedField() {
    ParticipantMarketContextV1 context = fixedContext();
    AtomicReference<SxbOp141ProjectParticipantDerivedTickRequestV1T> capturedRequest =
        new AtomicReference<SxbOp141ProjectParticipantDerivedTickRequestV1T>();
    StarsectorParticipantDerivedTickProjectionV1 port =
        new StarsectorParticipantDerivedTickProjectionV1(
            request -> {
              capturedRequest.set(request);
              return projectedResponse();
            });

    StarsectorParticipantDerivedTickProjectionV1.ResultV1 first =
        port.projectWithContextPayload(
                Optional.of(context), repeat('5'), repeat('6'), 1_000_000L, 2L)
            .get();
    SxbOp141ProjectParticipantDerivedTickRequestV1T firstRequest = capturedRequest.get();
    StarsectorParticipantDerivedTickProjectionV1.ResultV1 second =
        port.projectWithContextPayload(
                Optional.of(context), repeat('5'), repeat('6'), 1_000_000L, 2L)
            .get();

    SxbOp141ProjectParticipantDerivedTickRequestV1T secondRequest = capturedRequest.get();
    assertEquals(
        firstRequest.getHasParticipantContextPayload(),
        secondRequest.getHasParticipantContextPayload());
    assertEquals(
        firstRequest.getParticipantContextPayloadIsNull(),
        secondRequest.getParticipantContextPayloadIsNull());
    assertEquals(
        firstRequest.getParticipantContextPayload(), secondRequest.getParticipantContextPayload());
    assertEquals(
        firstRequest.getMarketBaseSnapshotHash(), secondRequest.getMarketBaseSnapshotHash());
    assertEquals(
        firstRequest.getPreviousLiquiditySnapshotHash(),
        secondRequest.getPreviousLiquiditySnapshotHash());
    assertEquals(
        firstRequest.getSyntheticActivityUnits(), secondRequest.getSyntheticActivityUnits());
    assertEquals(firstRequest.getTick(), secondRequest.getTick());
    assertTrue(firstRequest.getParticipantContextPayload().startsWith("SXB-PMC-1:"));
    assertEquals(repeat('5'), firstRequest.getMarketBaseSnapshotHash());
    assertEquals(repeat('6'), firstRequest.getPreviousLiquiditySnapshotHash());
    assertEquals(1_000_000L, firstRequest.getSyntheticActivityUnits());
    assertEquals(2L, firstRequest.getTick());

    assertEquals(1, first.activeSourceCount());
    assertTrue(first.eventApplied());
    assertEquals(2L, first.projection().observation().tick());
    assertEquals(-55_068L, first.projection().observation().retailFlowPpm().ppm());
    assertEquals(-14_272L, first.projection().observation().institutionFlowPpm().ppm());
    assertEquals(0L, first.projection().observation().factionFlowPpm().ppm());
    assertEquals(297_247L, first.projection().observation().retailParticipationPpm().ppm());
    assertEquals(399_287L, first.projection().observation().institutionParticipationPpm().ppm());
    assertEquals(100_000L, first.projection().observation().factionParticipationPpm().ppm());
    assertEquals(-100_000L, first.projection().observation().flowPressureBps().minorUnits());
    assertEquals(160_395L, first.projection().observation().attentionPpm().ppm());
    assertEquals(80_582L, first.projection().observation().liquidityStressPpm().ppm());
    assertEquals("coverage-61be5f4873d7-2", first.projection().coverage().coverageId());
    assertEquals(1, first.projection().coverage().eventInputCount());
    assertEquals(
        "01bec2549d753c1ced89b97dd8bd58160bb5e15c0a11adcd2c83aa902e02035e",
        first.projection().coverage().coverageHash());
    assertEquals(
        "f5f7d8a298a38d5e5ab251a31ba0ad4f39c67168f3b098d3eac5b25a70dd17da",
        first.projection().observation().observationHash());
    assertEquals(
        "019ef2cd072e0d4ca876a001e95677511d4444e344acfc5162094726cf723e11",
        first.projection().liquidityInput().inputHash());
    assertEquals(
        first.projection().liquidityInput().inputHash(),
        second.projection().liquidityInput().inputHash());
    assertEquals(
        first.projection().observation().observationHash(),
        second.projection().observation().observationHash());
  }

  @Test
  void unavailableAndMalformedResponsesFailClosed() {
    ParticipantMarketContextV1 context = fixedContext();
    AtomicReference<SxbOp141ProjectParticipantDerivedTickRequestV1T> capturedRequest =
        new AtomicReference<SxbOp141ProjectParticipantDerivedTickRequestV1T>();
    StarsectorParticipantDerivedTickProjectionV1 unavailable =
        new StarsectorParticipantDerivedTickProjectionV1(
            request -> {
              capturedRequest.set(request);
              return unavailableResponse();
            });
    Optional<StarsectorParticipantDerivedTickProjectionV1.ResultV1> empty =
        unavailable.projectWithContextPayload(
            Optional.empty(), repeat('5'), repeat('6'), 1_000_000L, 2L);
    assertFalse(empty.isPresent());
    assertTrue(capturedRequest.get().getParticipantContextPayloadIsNull());

    StarsectorParticipantDerivedTickProjectionV1 overflow =
        new StarsectorParticipantDerivedTickProjectionV1(
            request -> invalidResponse("SXB-PARTICIPANT-FLOW-OVERFLOW"));
    assertThrows(
        ArithmeticException.class,
        () ->
            overflow.projectWithContextPayload(
                Optional.of(context), repeat('5'), repeat('6'), 1_000_000L, 2L));

    StarsectorParticipantDerivedTickProjectionV1 malformed =
        new StarsectorParticipantDerivedTickProjectionV1(
            request ->
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.PROJECT_PARTICIPANT_DERIVED_TICK,
                    LiveStatus.PROJECTED,
                    null,
                    new SxbOp141ProjectParticipantDerivedTickResultV1T()));
    assertThrows(
        IllegalStateException.class,
        () ->
            malformed.projectWithContextPayload(
                Optional.of(context), repeat('5'), repeat('6'), 1_000_000L, 2L));

    StarsectorParticipantDerivedTickProjectionV1 hashMismatch =
        new StarsectorParticipantDerivedTickProjectionV1(
            request -> {
              ResponseEnvelopeV1T response = projectedResponse();
              response
                  .getHighResult()
                  .asSxbOp141ProjectParticipantDerivedTickResultV1()
                  .getResult()
                  .setCoverageHash(repeat('0'));
              return response;
            });
    assertThrows(
        IllegalStateException.class,
        () ->
            hashMismatch.projectWithContextPayload(
                Optional.of(context), repeat('5'), repeat('6'), 1_000_000L, 2L));
  }

  private static ParticipantMarketContextV1 fixedContext() {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.INDUSTRY_DISRUPTION,
            "readable-source",
            10L,
            "market-a",
            "hegemony",
            Optional.of("vanilla:ore"),
            RatePpm.ofPpm(200_000L),
            RateBps.ofMinorUnits(-2_000_000L),
            RatePpm.ofUnitInterval(250_000L),
            RatePpm.ofUnitInterval(50_000L),
            RatePpm.ofUnitInterval(800_000L),
            7);
    return ParticipantTestContextFactoryV1.context(
        "equity:a", 10L, Collections.singletonList(signal));
  }

  private static ResponseEnvelopeV1T unavailableResponse() {
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.PROJECT_PARTICIPANT_DERIVED_TICK,
        LiveStatus.UNAVAILABLE,
        null,
        new SxbOp141ProjectParticipantDerivedTickResultV1T());
  }

  private static ResponseEnvelopeV1T invalidResponse(String diagnosticCode) {
    ResponseEnvelopeV1T response =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PROJECT_PARTICIPANT_DERIVED_TICK,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp141ProjectParticipantDerivedTickResultV1T());
    response.setDiagnosticCode(diagnosticCode);
    return response;
  }

  private static ResponseEnvelopeV1T projectedResponse() {
    SxbParticipantDerivedTickFlowMetricsViewV1T metrics =
        new SxbParticipantDerivedTickFlowMetricsViewV1T();
    metrics.setRetailFlowPpm(-55_068L);
    metrics.setInstitutionFlowPpm(-14_272L);
    metrics.setFactionFlowPpm(0L);
    metrics.setRetailParticipationPpm(297_247L);
    metrics.setInstitutionParticipationPpm(399_287L);
    metrics.setFactionParticipationPpm(100_000L);
    metrics.setFlowPressureBps(-100_000L);
    metrics.setAttentionPpm(160_395L);
    metrics.setLiquidityStressPpm(80_582L);
    metrics.setCoverageId("coverage-61be5f4873d7-2");
    metrics.setEventInputCount(1L);
    SxbParticipantDerivedTickDerivedTickResultViewV1T view =
        new SxbParticipantDerivedTickDerivedTickResultViewV1T();
    view.setTickInputId("derived-02bc6258c32abd9d53451f5b-2");
    view.setActiveSourceCount(1L);
    view.setEventApplied(true);
    view.setFlowMetrics(metrics);
    view.setCoverageHash("01bec2549d753c1ced89b97dd8bd58160bb5e15c0a11adcd2c83aa902e02035e");
    view.setObservationHash("f5f7d8a298a38d5e5ab251a31ba0ad4f39c67168f3b098d3eac5b25a70dd17da");
    view.setLiquidityInputHash("019ef2cd072e0d4ca876a001e95677511d4444e344acfc5162094726cf723e11");
    SxbOp141ProjectParticipantDerivedTickResultV1T result =
        new SxbOp141ProjectParticipantDerivedTickResultV1T();
    result.setResult(view);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.PROJECT_PARTICIPANT_DERIVED_TICK, LiveStatus.PROJECTED, null, result);
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
