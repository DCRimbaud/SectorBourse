/*
 * 职责：验证 ABI95 生成 typed 请求、流指标还原、哈希闭合和失败边界。
 * 边界：使用假 typed 响应和纯值合约，不加载 DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp095ProjectParticipantFlowRequestV1T;
import sxb.protocol.SxbOp095ProjectParticipantFlowResultV1T;
import sxb.protocol.SxbParticipantFlowEngineMetricsViewV1T;

class StarsectorParticipantFlowCalculatorV1Test {
  @Test
  void serializesTypedFlowFactsAndClosesBaselineHashes() {
    AtomicReference<SxbOp095ProjectParticipantFlowRequestV1T> captured =
        new AtomicReference<SxbOp095ProjectParticipantFlowRequestV1T>();
    StarsectorParticipantFlowCalculatorV1 port =
        new StarsectorParticipantFlowCalculatorV1(
            request -> {
              captured.set(request);
              return baselineResponse();
            });

    ParticipantFlowProjectionV1 projection = port.project(request(Optional.empty()));

    SxbOp095ProjectParticipantFlowRequestV1T request = captured.get();
    assertEquals("stock-001", request.getOpen().getInstrumentId());
    assertEquals(300_000L, request.getOpen().getRetailParticipationPpm());
    assertEquals(
        "02e6479b5a6bb2235adff698a8fd4c096886a41dd5a0673dc64e6a3d417b0ea3",
        request.getPolicy().getPolicyHash());
    assertNull(request.getEvent());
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
    assertEquals(95, LiveOperation.PROJECT_PARTICIPANT_FLOW);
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
  void propagatesTypedDomainAndOverflowFailuresAndRejectsMissingMetrics() {
    ParticipantFlowRequestV1 request = request(Optional.empty());
    ResponseEnvelopeV1T invalid =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PROJECT_PARTICIPANT_FLOW,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp095ProjectParticipantFlowResultV1T());
    invalid.setDiagnosticCode("SXB-PARTICIPANT-FLOW-INPUT");
    IllegalArgumentException diagnostic =
        assertThrows(
            IllegalArgumentException.class,
            () -> StarsectorParticipantFlowCalculatorV1.parseResponse(request, invalid));
    assertEquals("SXB-PARTICIPANT-FLOW-INPUT", diagnostic.getMessage());

    ResponseEnvelopeV1T overflow =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PROJECT_PARTICIPANT_FLOW,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp095ProjectParticipantFlowResultV1T());
    overflow.setDiagnosticCode("SXB-PARTICIPANT-FLOW-OVERFLOW");
    assertThrows(
        ArithmeticException.class,
        () -> StarsectorParticipantFlowCalculatorV1.parseResponse(request, overflow));

    ResponseEnvelopeV1T missingMetrics =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PROJECT_PARTICIPANT_FLOW,
            LiveStatus.PROJECTED,
            null,
            new SxbOp095ProjectParticipantFlowResultV1T());
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorParticipantFlowCalculatorV1.parseResponse(request, missingMetrics));

    ResponseEnvelopeV1T invalidMetric = baselineResponse();
    invalidMetric
        .getResult()
        .asSxbOp095ProjectParticipantFlowResultV1()
        .getMetrics()
        .setRetailParticipationPpm(1_000_001L);
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorParticipantFlowCalculatorV1.parseResponse(request, invalidMetric));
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

  private static ResponseEnvelopeV1T baselineResponse() {
    return response(0L, 600_629L, 91_852L);
  }

  private static ResponseEnvelopeV1T activeResponse() {
    return response(876L, 650_629L, 92_083L);
  }

  private static ResponseEnvelopeV1T response(long factionFlow, long attention, long stress) {
    boolean active = factionFlow != 0L;
    SxbParticipantFlowEngineMetricsViewV1T metrics = new SxbParticipantFlowEngineMetricsViewV1T();
    metrics.setRetailFlowPpm(179_316L);
    metrics.setInstitutionFlowPpm(23_957L);
    metrics.setFactionFlowPpm(factionFlow);
    metrics.setRetailParticipationPpm(308_965L);
    metrics.setInstitutionParticipationPpm(401_197L);
    metrics.setFactionParticipationPpm(active ? 100_043L : 100_000L);
    metrics.setFlowPressureBps(active ? 10_996L : 993L);
    metrics.setAttentionPpm(attention);
    metrics.setLiquidityStressPpm(stress);
    metrics.setCoverageId("coverage-5e321f033676-2");
    metrics.setEventInputCount(active ? 1L : 0L);
    SxbOp095ProjectParticipantFlowResultV1T result = new SxbOp095ProjectParticipantFlowResultV1T();
    result.setMetrics(metrics);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.PROJECT_PARTICIPANT_FLOW, LiveStatus.PROJECTED, null, result);
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
