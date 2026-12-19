/*
 * 职责：验证 ABI95 请求编码、流指标还原、哈希闭合、事件差异和畸形响应拒绝。
 * 边界：使用假原生响应和纯值合约，不加载 DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowProjectionV1;
import org.sectorbourse.contracts.participant.ParticipantFlowRequestV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;

class StarsectorParticipantFlowCalculatorV1Test {
  @Test
  void serializesRawFlowFactsAndClosesBaselineHashes() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorParticipantFlowCalculatorV1 port =
        new StarsectorParticipantFlowCalculatorV1(
            request -> {
              captured.set(request);
              return baselineResponse();
            });

    ParticipantFlowProjectionV1 projection = port.project(request(Optional.empty()));

    assertTrue(captured.get().contains("\"instrumentId\":\"stock-001\""));
    assertTrue(captured.get().contains("\"retailParticipationPpm\":300000"));
    assertTrue(
        captured
            .get()
            .contains(
                "\"policyHash\":\"02e6479b5a6bb2235adff698a8fd4c096886a41dd5a0673dc64e6a3d417b0ea3\""));
    assertTrue(captured.get().contains("\"event\":null"));
    assertEquals(179_316L, projection.observation().retailFlowPpm().ppm());
    assertEquals(23_957L, projection.observation().institutionFlowPpm().ppm());
    assertEquals(0L, projection.observation().factionFlowPpm().ppm());
    assertEquals(993L, projection.observation().flowPressureBps().minorUnits());
    assertEquals(600_629L, projection.observation().attentionPpm().ppm());
    assertEquals(91_852L, projection.observation().liquidityStressPpm().ppm());
    assertEquals("coverage-5e321f033676-2", projection.coverage().coverageId());
    assertEquals(0, projection.coverage().eventInputCount());
    assertEquals(
        "2c676734963135565ea7a7e1199f83cd19bbfd07ccd2c76ff6670c1f487e2be8",
        projection.coverage().coverageHash());
    assertEquals(
        "5168aeb1c2cba1ffa51e487562f8b37f8e31daa7af09d78932a337eec7cb9a8d",
        projection.observation().observationHash());
    assertEquals(
        "5d53cb6d051164164ad9f64e2510dbe018ded5a3e97021e6374376704260e1ca",
        projection.liquidityInput().inputHash());
    assertEquals(95, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_PARTICIPANT_FLOW);
  }

  @Test
  void restoresActiveEventMetricsWithoutLeakingEventInternals() {
    StarsectorParticipantFlowCalculatorV1 port =
        new StarsectorParticipantFlowCalculatorV1(request -> activeResponse());

    ParticipantFlowProjectionV1 projection =
        port.project(
            request(
                Optional.of(
                    event(
                        RatePpm.ofUnitInterval(1_000_000L),
                        RateBps.ofMinorUnits(RateBps.RAW_PER_BPS)))));

    assertEquals(876L, projection.observation().factionFlowPpm().ppm());
    assertEquals(100_043L, projection.observation().factionParticipationPpm().ppm());
    assertEquals(10_996L, projection.observation().flowPressureBps().minorUnits());
    assertEquals(650_629L, projection.observation().attentionPpm().ppm());
    assertEquals(92_083L, projection.observation().liquidityStressPpm().ppm());
    assertEquals(1, projection.coverage().eventInputCount());
    assertEquals(
        "e9760d51bb975da24c1c23c084bfa46b8c3da8882c6537feb6b675ae2ce1f1b6",
        projection.coverage().coverageHash());
    assertEquals(
        "30fe73fa6902db15b5766e680b6f32fa5aa74552d3dae23df7439b72fa7114a2",
        projection.observation().observationHash());
    assertEquals(
        "3d1efe962ece1ee23a4da661ff5eb2bb571ab8d3bcc884c42b0e0a1c9d1f5fff",
        projection.liquidityInput().inputHash());
  }

  @Test
  void propagatesDomainAndOverflowFailuresAndRejectsMalformedResponses() {
    ParticipantFlowRequestV1 request = request(Optional.empty());
    IllegalArgumentException diagnostic =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                StarsectorParticipantFlowCalculatorV1.parseResponse(
                    request,
                    "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                        + "\"diagnosticCode\":\"SXB-PARTICIPANT-FLOW-INPUT\",\"metrics\":null}"));
    assertEquals("SXB-PARTICIPANT-FLOW-INPUT", diagnostic.getMessage());
    assertThrows(
        ArithmeticException.class,
        () ->
            StarsectorParticipantFlowCalculatorV1.parseResponse(
                request,
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\"SXB-PARTICIPANT-FLOW-OVERFLOW\","
                    + "\"metrics\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorParticipantFlowCalculatorV1.parseResponse(
                request,
                baselineResponse().replace("\"metrics\":", "\"extra\":true,\"metrics\":")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorParticipantFlowCalculatorV1.parseResponse(
                request,
                baselineResponse()
                    .replace("\"flowPressureBps\":993", "\"flowPressureBps\":\"993\"")));
  }

  private static ParticipantFlowRequestV1 request(Optional<ParticipantEventInputV1> event) {
    ParticipantFlowPolicyV1 policy = policy();
    ParticipantFlowStateV1 state = state(policy);
    return ParticipantFlowRequestV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "tick-input-001",
        open(),
        state,
        policy,
        event,
        repeat('5'),
        MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
        repeat('6'),
        Quantity.ofUnits(1_000_000L),
        2L);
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

  private static ParticipantFlowStateV1 state(ParticipantFlowPolicyV1 policy) {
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
        RatePpm.ofUnitInterval(0L),
        Quantity.ofUnits(5_000L),
        RatePpm.ofUnitInterval(750_000L),
        RateBps.ofMinorUnits(25_000L),
        RatePpm.ofUnitInterval(0L),
        RatePpm.ofUnitInterval(0L),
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
        RatePpm.ofUnitInterval(100_000L));
  }

  private static ParticipantEventInputV1 event(RatePpm activation, RateBps pressureDeltaBps) {
    return ParticipantEventInputV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "event-001",
        "stock-001",
        0L,
        2L,
        RatePpm.ofPpm(50_000L),
        pressureDeltaBps,
        activation,
        RatePpm.ofUnitInterval(250_000L));
  }

  private static String baselineResponse() {
    return response(0, 600_629, 91_852);
  }

  private static String activeResponse() {
    return response(876, 650_629, 92_083);
  }

  private static String response(long factionFlow, long attention, long stress) {
    return "{"
        + "\"schemaVersion\":1,\"status\":\"PROJECTED\",\"diagnosticCode\":null,"
        + "\"metrics\":{"
        + "\"retailFlowPpm\":179316,\"institutionFlowPpm\":23957,"
        + "\"factionFlowPpm\":"
        + factionFlow
        + ",\"retailParticipationPpm\":308965,"
        + "\"institutionParticipationPpm\":401197,"
        + "\"factionParticipationPpm\":"
        + (factionFlow == 0L ? 100000L : 100043L)
        + ",\"flowPressureBps\":"
        + (factionFlow == 0L ? 993L : 10996L)
        + ",\"attentionPpm\":"
        + attention
        + ",\"liquidityStressPpm\":"
        + stress
        + ",\"coverageId\":\"coverage-5e321f033676-2\","
        + "\"eventInputCount\":"
        + (factionFlow == 0L ? 0 : 1)
        + "}}";
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
