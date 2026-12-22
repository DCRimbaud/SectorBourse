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

class StarsectorParticipantDerivedTickProjectionV1Test {
  @Test
  void projectsFrozenVectorAndRebuildsEveryClosedField() {
    ParticipantMarketContextV1 context = fixedContext();
    AtomicReference<String> capturedRequest = new AtomicReference<String>();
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
    String firstRequest = capturedRequest.get();
    StarsectorParticipantDerivedTickProjectionV1.ResultV1 second =
        port.projectWithContextPayload(
                Optional.of(context), repeat('5'), repeat('6'), 1_000_000L, 2L)
            .get();

    assertEquals(firstRequest, capturedRequest.get());
    assertTrue(firstRequest.contains("\"participantContextPayload\":\"SXB-PMC-1:"));
    assertTrue(firstRequest.contains("\"marketBaseSnapshotHash\":\"" + repeat('5') + "\""));
    assertTrue(firstRequest.contains("\"previousLiquiditySnapshotHash\":\"" + repeat('6') + "\""));
    assertTrue(firstRequest.contains("\"syntheticActivityUnits\":1000000"));
    assertTrue(firstRequest.contains("\"tick\":2"));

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
    AtomicReference<String> capturedRequest = new AtomicReference<String>();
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
    assertTrue(capturedRequest.get().contains("\"participantContextPayload\":null"));

    StarsectorParticipantDerivedTickProjectionV1 overflow =
        new StarsectorParticipantDerivedTickProjectionV1(
            request -> invalidResponse("SXB-PARTICIPANT-FLOW-OVERFLOW"));
    assertThrows(
        ArithmeticException.class,
        () ->
            overflow.projectWithContextPayload(
                Optional.of(context), repeat('5'), repeat('6'), 1_000_000L, 2L));

    StarsectorParticipantDerivedTickProjectionV1 malformed =
        new StarsectorParticipantDerivedTickProjectionV1(request -> "{}");
    assertThrows(
        IllegalStateException.class,
        () ->
            malformed.projectWithContextPayload(
                Optional.of(context), repeat('5'), repeat('6'), 1_000_000L, 2L));

    StarsectorParticipantDerivedTickProjectionV1 hashMismatch =
        new StarsectorParticipantDerivedTickProjectionV1(
            request ->
                projectedResponse()
                    .replace(
                        "01bec2549d753c1ced89b97dd8bd58160bb5e15c0a11adcd2c83aa902e02035e",
                        "0000000000000000000000000000000000000000000000000000000000000000"));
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

  private static String unavailableResponse() {
    return "{\"schemaVersion\":1,\"status\":\"UNAVAILABLE\",\"diagnosticCode\":null,\"result\":null}";
  }

  private static String invalidResponse(String diagnosticCode) {
    return "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\""
        + diagnosticCode
        + "\",\"result\":null}";
  }

  private static String projectedResponse() {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"diagnosticCode\":null,\"result\":{"
        + "\"tickInputId\":\"derived-02bc6258c32abd9d53451f5b-2\","
        + "\"activeSourceCount\":1,"
        + "\"eventApplied\":true,"
        + "\"flowMetrics\":{"
        + "\"retailFlowPpm\":-55068,"
        + "\"institutionFlowPpm\":-14272,"
        + "\"factionFlowPpm\":0,"
        + "\"retailParticipationPpm\":297247,"
        + "\"institutionParticipationPpm\":399287,"
        + "\"factionParticipationPpm\":100000,"
        + "\"flowPressureBps\":-100000,"
        + "\"attentionPpm\":160395,"
        + "\"liquidityStressPpm\":80582,"
        + "\"coverageId\":\"coverage-61be5f4873d7-2\","
        + "\"eventInputCount\":1},"
        + "\"coverageHash\":\"01bec2549d753c1ced89b97dd8bd58160bb5e15c0a11adcd2c83aa902e02035e\","
        + "\"observationHash\":\"f5f7d8a298a38d5e5ab251a31ba0ad4f39c67168f3b098d3eac5b25a70dd17da\","
        + "\"liquidityInputHash\":\"019ef2cd072e0d4ca876a001e95677511d4444e344acfc5162094726cf723e11\"}}";
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
