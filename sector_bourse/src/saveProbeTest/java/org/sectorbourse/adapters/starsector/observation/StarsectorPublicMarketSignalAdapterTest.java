/*
 * 测试职责：验证 ABI131/ABI139 typed 请求、空批次映射、降级诊断和闭合状态。
 * 边界：使用纯值夹具与假 typed 响应，不启动 DLL、游戏或存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.modules.equity.EconomyCompanyProjectionService;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp131AdaptPublicMarketSignalSourcesRequestV1T;
import sxb.protocol.SxbOp131AdaptPublicMarketSignalSourcesResultV1T;
import sxb.protocol.SxbOp139AssembleProductionPublicMarketSignalsRequestV1T;
import sxb.protocol.SxbOp139AssembleProductionPublicMarketSignalsResultV1T;

class StarsectorPublicMarketSignalAdapterTest {
  private static final long DAY = 10L;

  @Test
  void encodesSeparateTypedSourcesAndPreservesOptionalPersistedAvailability() {
    Fixture fixture = fixture();
    GamePublicEventObservation event =
        new GamePublicEventObservation(
                "listener.player_battle_finished",
                "event-a",
                "signal_attention",
                "market-a",
                "hegemony",
                Collections.singletonList("food"))
            .withProjectedSourceHash(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");

    SxbOp131AdaptPublicMarketSignalSourcesRequestV1T source =
        StarsectorPublicMarketSignalAdapter.encodeSourceRequest(
            fixture.snapshot, fixture.projections, DAY, Collections.singletonList(event));
    assertEquals(DAY, source.getCurrentDay());
    assertEquals(0, source.getMarkets().length);
    assertEquals(0, source.getCompanies().length);
    assertEquals(1, source.getEvents().length);
    assertEquals("event-a", source.getEvents()[0].getEventId());
    assertEquals(131, LiveOperation.ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES);

    SxbOp139AssembleProductionPublicMarketSignalsRequestV1T production =
        StarsectorPublicMarketSignalAdapter.encodeProductionRequest(
            fixture.snapshot, fixture.projections, DAY, Collections.singletonList(event), null);
    assertEquals(DAY, production.getCurrentDay());
    assertEquals(1, production.getManagedEvents().length);
    assertTrue(production.getHasPersistedEvents());
    assertTrue(production.getPersistedEventsIsNull());
    assertEquals(139, LiveOperation.ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS);

    SxbOp139AssembleProductionPublicMarketSignalsRequestV1T persistedAvailable =
        StarsectorPublicMarketSignalAdapter.encodeProductionRequest(
            fixture.snapshot,
            fixture.projections,
            DAY,
            Collections.singletonList(event),
            Collections.singletonList(event));
    assertTrue(persistedAvailable.getHasPersistedEvents());
    assertFalse(persistedAvailable.getPersistedEventsIsNull());
    assertEquals(1, persistedAvailable.getPersistedEvents().length);
  }

  @Test
  void mapsEmptyTypedBatchesAndEnforcesDegradedDiagnostic() {
    ResponseEnvelopeV1T sourceResponse =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES,
            LiveStatus.ADAPTED,
            null,
            new SxbOp131AdaptPublicMarketSignalSourcesResultV1T());
    SxbOp131AdaptPublicMarketSignalSourcesResultV1T sourceResult =
        sourceResponse.getHighResult().asSxbOp131AdaptPublicMarketSignalSourcesResultV1();
    sourceResult.setBatches(new sxb.protocol.SxbPublicMarketSignalSourcesBatchViewV1T[0]);
    Map<String, PublicMarketSignalBatchV1> source =
        StarsectorPublicMarketSignalAdapter.parseSourceResponse(sourceResponse);
    assertTrue(source.isEmpty());

    ResponseEnvelopeV1T degraded =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS,
            LiveStatus.ADAPTED_DEGRADED,
            null,
            new SxbOp139AssembleProductionPublicMarketSignalsResultV1T());
    degraded.setDiagnosticCode("SXB-PUBLIC-SIGNAL-SOURCE-PERSISTED-EVENTS-UNAVAILABLE");
    SxbOp139AssembleProductionPublicMarketSignalsResultV1T degradedResult =
        degraded.getHighResult().asSxbOp139AssembleProductionPublicMarketSignalsResultV1();
    degradedResult.setBatches(new sxb.protocol.SxbPublicMarketSignalSourcesBatchViewV1T[0]);
    assertTrue(
        StarsectorPublicMarketSignalAdapter.parseProductionResponse(degraded, false).isEmpty());
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorPublicMarketSignalAdapter.parseProductionResponse(degraded, true));

    degraded.setDiagnosticCode(null);
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorPublicMarketSignalAdapter.parseProductionResponse(degraded, false));
  }

  private static Fixture fixture() {
    EconomySectorClassificationBatchV1 classifications =
        new EconomySectorClassificationBatchV1(Collections.emptyList());
    EconomyCompanyProjectionBatchV1 projections =
        new EconomyCompanyProjectionService().project(classifications, DAY);
    GameEconomySnapshot snapshot =
        new GameEconomySnapshot(
            new GameRuntimeIdentity(
                "0.98a", "cycle 1", "player", "hegemony", "seed-a", "normal", false),
            1,
            1,
            0,
            0,
            0,
            0,
            0,
            Collections.emptyList(),
            1,
            1,
            0,
            Collections.emptyList(),
            Collections.<GameMarketObservation>emptyList(),
            classifications);
    return new Fixture(snapshot, projections);
  }

  private static final class Fixture {
    final GameEconomySnapshot snapshot;
    final EconomyCompanyProjectionBatchV1 projections;

    Fixture(GameEconomySnapshot snapshot, EconomyCompanyProjectionBatchV1 projections) {
      this.snapshot = snapshot;
      this.projections = projections;
    }
  }
}
