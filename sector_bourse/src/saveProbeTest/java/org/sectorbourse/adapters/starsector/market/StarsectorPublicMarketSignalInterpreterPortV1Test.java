/*
 * 职责：验证公开信号解释端口的 ABI83 typed 请求、合同映射和失败边界。
 * 边界：使用纯值批次和假 typed 响应，不加载 DLL、启动游戏或访问存档。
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
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp083InterpretPublicMarketSignalRequestV1T;
import sxb.protocol.SxbOp083InterpretPublicMarketSignalResultV1T;
import sxb.protocol.SxbPublicMarketSignalInterpreterEventResultV1T;

class StarsectorPublicMarketSignalInterpreterPortV1Test {
  @Test
  void serializesTypedBatchAndParsesGeneratedEvent() {
    PublicMarketSignalBatchV1 batch = batch();
    String eventId = "public-26a433baceb1afbc14bb73aedf0b35fe";
    AtomicReference<SxbOp083InterpretPublicMarketSignalRequestV1T> captured =
        new AtomicReference<SxbOp083InterpretPublicMarketSignalRequestV1T>();
    StarsectorPublicMarketSignalInterpreterPortV1 port =
        new StarsectorPublicMarketSignalInterpreterPortV1(
            request -> {
              captured.set(request);
              return new StarsectorPublicMarketSignalInterpreterPortV1.TypedProjectionV1(
                  LiveStatus.INTERPRETED,
                  event(eventId, "equity:a", 5L, 0L, -1_250L, -5_000L, 62_500L, 12_500L));
            });

    Optional<ParticipantEventInputV1> result = port.interpret("equity:a", 5L, 0L, batch);

    SxbOp083InterpretPublicMarketSignalRequestV1T request = captured.get();
    assertEquals("equity:a", request.getInstrumentId());
    assertEquals(5L, request.getDayId());
    assertEquals(0L, request.getTick());
    assertEquals("equity:a", request.getBatch().getInstrumentId());
    assertEquals(batch.batchHash(), request.getBatch().getBatchHash());
    assertEquals(1, request.getBatch().getSignals().length);
    assertEquals(-5_000L, request.getBatch().getSignals()[0].getAttentionDeltaPpm());
    assertEquals(-20_000L, request.getBatch().getSignals()[0].getPressureDeltaBps());
    assertEquals(250_000L, request.getBatch().getSignals()[0].getFactionActivationPpm());
    assertEquals(50_000L, request.getBatch().getSignals()[0].getLiquidityReductionPpm());
    assertEquals(250_000L, request.getBatch().getSignals()[0].getSourceWeightPpm());

    assertTrue(result.isPresent());
    assertEquals(eventId, result.get().eventId());
    assertEquals(-1_250L, result.get().attentionDeltaPpm().ppm());
    assertEquals(-5_000L, result.get().pressureDeltaBps().minorUnits());
    assertEquals(62_500L, result.get().factionActivationPpm().ppm());
    assertEquals(12_500L, result.get().liquidityReductionPpm().ppm());
    assertEquals(64, result.get().inputHash().length());
    assertEquals(83, LiveOperation.INTERPRET_PUBLIC_MARKET_SIGNAL);
  }

  @Test
  void mapsEmptyAndRejectsInvalidOrOutOfRangeResponses() {
    assertFalse(
        StarsectorPublicMarketSignalInterpreterPortV1.validate(
                new StarsectorPublicMarketSignalInterpreterPortV1.TypedProjectionV1(
                    LiveStatus.EMPTY, null))
            .isPresent());

    ResponseEnvelopeV1T invalid =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.INTERPRET_PUBLIC_MARKET_SIGNAL,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp083InterpretPublicMarketSignalResultV1T());
    invalid.setDiagnosticCode("SXB-PUBLIC-SIGNAL-BATCH-HASH");
    IllegalArgumentException rejected =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                LiveRuntimeTypedOperationV1.requireStatus(
                    invalid, LiveStatus.INTERPRETED, LiveStatus.EMPTY));
    assertEquals("SXB-PUBLIC-SIGNAL-BATCH-HASH", rejected.getMessage());

    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPublicMarketSignalInterpreterPortV1.validate(
                new StarsectorPublicMarketSignalInterpreterPortV1.TypedProjectionV1(
                    LiveStatus.INTERPRETED, null)));

    SxbPublicMarketSignalInterpreterEventResultV1T outOfRange =
        event("public-a", "equity:a", 0L, 0L, 0L, 0L, 1_000_001L, 0L);
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPublicMarketSignalInterpreterPortV1.validate(
                new StarsectorPublicMarketSignalInterpreterPortV1.TypedProjectionV1(
                    LiveStatus.INTERPRETED, outOfRange)));
  }

  private static SxbPublicMarketSignalInterpreterEventResultV1T event(
      String eventId,
      String instrumentId,
      long dayId,
      long tick,
      long attention,
      long pressure,
      long faction,
      long liquidity) {
    SxbPublicMarketSignalInterpreterEventResultV1T event =
        new SxbPublicMarketSignalInterpreterEventResultV1T();
    event.setEventId(eventId);
    event.setInstrumentId(instrumentId);
    event.setDayId(dayId);
    event.setTick(tick);
    event.setAttentionDeltaPpm(attention);
    event.setPressureDeltaBps(pressure);
    event.setFactionActivationPpm(faction);
    event.setLiquidityReductionPpm(liquidity);
    event.setInputHash(repeat('a'));
    return event;
  }

  private static PublicMarketSignalBatchV1 batch() {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.fromRustProjection(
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
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.<RateBps>empty(),
            Optional.<RatePpm>empty(),
            5,
            RateBps.ofMinorUnits(-5_000L),
            repeat('b'));
    return PublicMarketSignalBatchV1.fromRustProjection(
        "equity:a", Arrays.asList(signal), repeat('c'));
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
