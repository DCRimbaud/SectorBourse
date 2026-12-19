/*
 * 职责：验证公开信号解释端口的 ABI83 请求、合同映射和严格响应解析。
 * 边界：使用纯值批次和假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalHashVerifier;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

class StarsectorPublicMarketSignalInterpreterPortV1Test {
  @Test
  void serializesRawBatchAndParsesRustEvent() {
    PublicMarketSignalBatchV1 batch = batch();
    String eventId =
        PublicMarketSignalHashVerifier.assignmentId(batch.batchHash(), "equity:a", 5L, 0L);
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorPublicMarketSignalInterpreterPortV1 port =
        new StarsectorPublicMarketSignalInterpreterPortV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"INTERPRETED\",\"event\":{"
                  + "\"eventId\":\""
                  + eventId
                  + "\","
                  + "\"instrumentId\":\"equity:a\",\"dayId\":5,\"tick\":0,"
                  + "\"attentionDeltaPpm\":-1250,\"pressureDeltaBps\":-5000,"
                  + "\"factionActivationPpm\":62500,"
                  + "\"liquidityReductionPpm\":12500},\"diagnosticCode\":null}";
            });

    Optional<ParticipantEventInputV1> result = port.interpret("equity:a", 5L, 0L, batch);

    assertEquals(
        "{\"instrumentId\":\"equity:a\",\"dayId\":5,\"tick\":0,"
            + "\"batch\":{\"instrumentId\":\"equity:a\","
            + "\"batchHash\":\""
            + batch.batchHash()
            + "\","
            + "\"signals\":[{\"sourceDay\":0,\"expiresAfterDays\":5,"
            + "\"attentionDeltaPpm\":-5000,\"pressureDeltaBps\":-20000,"
            + "\"factionActivationPpm\":250000,\"liquidityReductionPpm\":50000,"
            + "\"sourceWeightPpm\":250000}]}}",
        captured.get());
    assertTrue(result.isPresent());
    assertEquals(eventId, result.get().eventId());
    assertEquals(-1_250L, result.get().attentionDeltaPpm().ppm());
    assertEquals(-5_000L, result.get().pressureDeltaBps().minorUnits());
    assertEquals(62_500L, result.get().factionActivationPpm().ppm());
    assertEquals(12_500L, result.get().liquidityReductionPpm().ppm());
    assertEquals(64, result.get().inputHash().length());
    assertEquals(83, SectorBourseNativeBridge.LIVE_OPERATION_INTERPRET_PUBLIC_MARKET_SIGNAL);
  }

  @Test
  void mapsEmptyAndRejectsInvalidMalformedOrOutOfRangeResponses() {
    assertFalse(
        StarsectorPublicMarketSignalInterpreterPortV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"EMPTY\",\"event\":null,"
                    + "\"diagnosticCode\":null}")
            .isPresent());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorPublicMarketSignalInterpreterPortV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"event\":null,"
                    + "\"diagnosticCode\":\"SXB-PUBLIC-SIGNAL-BATCH-HASH\"}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorPublicMarketSignalInterpreterPortV1.parseResponse("{}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPublicMarketSignalInterpreterPortV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INTERPRETED\",\"event\":{"
                    + "\"eventId\":\"public-a\",\"instrumentId\":\"equity:a\","
                    + "\"dayId\":0,\"tick\":0,\"attentionDeltaPpm\":0,"
                    + "\"pressureDeltaBps\":0,\"factionActivationPpm\":1000001,"
                    + "\"liquidityReductionPpm\":0},\"diagnosticCode\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPublicMarketSignalInterpreterPortV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"EMPTY\",\"event\":null,"
                    + "\"diagnosticCode\":null,\"extra\":true}"));
  }

  private static PublicMarketSignalBatchV1 batch() {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.INDUSTRY_DISRUPTION,
            "event-active",
            0L,
            "market-a",
            "faction-a",
            Optional.of("commodity-a"),
            RatePpm.ofPpm(-5000L),
            RateBps.ofMinorUnits(-20000L),
            RatePpm.ofUnitInterval(250000L),
            RatePpm.ofUnitInterval(50000L),
            RatePpm.ofUnitInterval(250000L),
            5);
    return new PublicMarketSignalBatchV1("equity:a", Arrays.asList(signal));
  }
}
