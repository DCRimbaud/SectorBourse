/*
 * 职责：验证参与者归因投影端口的原始字段序列化、严格响应解析和 fail-closed 行为。
 * 边界：使用内存上下文和假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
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

class StarsectorParticipantAttributionProjectionV1Test {
  @Test
  void serializesRawCommittedContextAndConsumesProjectedRustResponse() {
    ParticipantMarketContextV1 context = context();
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorParticipantAttributionProjectionV1 projection =
        new StarsectorParticipantAttributionProjectionV1(
            request -> {
              captured.set(request);
              return projectedResponse(1L);
            });

    StarsectorParticipantAttributionProjectionV1.ViewV1 model = projection.project(context, 10L);

    String request = captured.get();
    assertTrue(request.contains("\"instrumentId\":\"equity:a\""));
    assertTrue(request.contains("\"pressureDeltaBps\":-2000000"));
    assertTrue(request.contains("\"sourceWeightPpm\":800000"));
    assertTrue(request.contains("\"sourceHash\":\""));
    assertFalse(request.contains("\"effectivePressureDeltaBps\""));
    assertEquals(65, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_PARTICIPANT_ATTRIBUTION);
    assertEquals("equity:a", model.instrumentId());
    assertEquals(10L, model.gameDay());
    assertEquals(1L, model.activeSourceCount());
    assertEquals(1, model.sources().size());
    assertEquals(-1_600_000L, model.sources().get(0).effectivePressureDeltaBps());
    assertEquals("vanilla:ore", model.sources().get(0).relatedCommodityId());
  }

  @Test
  void rejectsMalformedFailureAndSemanticallyInconsistentResponses() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorParticipantAttributionProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"model\":null,\"diagnosticCode\":\"SXB-ATTRIBUTION-REQUEST\"}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorParticipantAttributionProjectionV1.parseResponse(projectedResponse(0L)));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorParticipantAttributionProjectionV1.parseResponse(
                projectedResponse(1L).replace("\"model\":{", "\"extra\":true,\"model\":{")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorParticipantAttributionProjectionV1.parseResponse(
                projectedResponse(1L).replace("INDUSTRY_DISRUPTION", "UNKNOWN_KIND")));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorParticipantAttributionProjectionV1.parseResponse("{}"));
  }

  private static ParticipantMarketContextV1 context() {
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
    return new ParticipantMarketBootstrapServiceV1(
            TestPublicMarketSignalInterpreterPortV1.INSTANCE,
            TestParticipantFlowCalculatorV1.INSTANCE,
            TestConflictAdaptationEngineV1.INSTANCE,
            TestParticipantMarketDayPlanPortV1.INSTANCE)
        .create(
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
            new PublicMarketSignalBatchV1("equity:a", java.util.Collections.singletonList(signal)),
            Optional.<ParticipantMarketContextV1>empty())
        .context();
  }

  private static String projectedResponse(long activeSourceCount) {
    return "{"
        + "\"schemaVersion\":1,"
        + "\"status\":\"PROJECTED\","
        + "\"model\":{"
        + "\"instrumentId\":\"equity:a\","
        + "\"gameDay\":10,"
        + "\"retailFlowPpm\":10000,"
        + "\"institutionFlowPpm\":20000,"
        + "\"factionFlowPpm\":30000,"
        + "\"retailParticipationPpm\":100000,"
        + "\"institutionParticipationPpm\":200000,"
        + "\"factionParticipationPpm\":300000,"
        + "\"externalFlowPressureBps\":40000,"
        + "\"attentionPpm\":500000,"
        + "\"liquidityStressPpm\":100000,"
        + "\"borrowSupplyHintUnits\":2,"
        + "\"retailSentimentPpm\":50000,"
        + "\"institutionValuationGapPpm\":-25000,"
        + "\"institutionTargetExposurePpm\":400000,"
        + "\"factionStrategicPressureBps\":30000,"
        + "\"warIntensityPpm\":100000,"
        + "\"expectedWarRiskBps\":20000,"
        + "\"warAdaptationPpm\":30000,"
        + "\"warFatiguePpm\":40000,"
        + "\"materialDamageSurpriseBps\":10000,"
        + "\"activeSourceCount\":"
        + activeSourceCount
        + ","
        + "\"sources\":[{"
        + "\"kind\":\"INDUSTRY_DISRUPTION\","
        + "\"sourceDay\":10,"
        + "\"marketId\":\"market-a\","
        + "\"relatedCommodityId\":\"vanilla:ore\","
        + "\"pressureDeltaBps\":-2000000,"
        + "\"effectivePressureDeltaBps\":-1600000,"
        + "\"attentionDeltaPpm\":100000,"
        + "\"sourceWeightPpm\":800000,"
        + "\"expiresAfterDays\":7"
        + "}]},"
        + "\"diagnosticCode\":null"
        + "}";
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
