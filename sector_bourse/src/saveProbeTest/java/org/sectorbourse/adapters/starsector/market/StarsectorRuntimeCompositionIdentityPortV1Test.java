/*
 * 测试职责：验证 ABI113 适配器转发完整市场状态、派生组件闭包并严格解析恢复摘要。
 * 边界：使用内存调用替身，不加载 DLL、启动游戏或访问存档。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeCompositionIdentityV1;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeComponentV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.modules.execution.fill.FillStagedCommitTestFixture;

class StarsectorRuntimeCompositionIdentityPortV1Test {
  @Test
  void forwardsFullMarketStatesAndParsesDerivedComponentClosure() {
    AtomicReference<String> captured = new AtomicReference<String>();
    String hash = repeat('b');
    StarsectorRuntimeCompositionIdentityPortV1 port =
        new StarsectorRuntimeCompositionIdentityPortV1(
            request -> {
              captured.set(request);
              return derivedResponse("runtime-fixture", hash);
            });
    FillStagedCommitMarketStateV1 market = FillStagedCommitTestFixture.validScenario().beforeMarket;
    String instrumentId = market.snapshot().instrumentId();

    CoreSessionRuntimeCompositionIdentityV1.DerivedIdentityV1 result =
        port.deriveRuntimeIdentity(
            "runtime-fixture",
            FillStagedCommitTestFixture.GENERATION,
            Collections.singletonMap(instrumentId, market),
            FillStagedCommitTestFixture.impactPolicy(),
            reservationPolicy(),
            new MarketRuntimeConfigurationV1(instrumentId, true, 1, true, false));

    assertEquals(hash, result.compositionHash());
    assertEquals(SessionRuntimeComponentV1.values().length, result.components().size());
    assertEquals("runtime-fixture/LEDGER", result.components().get(0).componentId());
    assertEquals(
        "runtime-fixture/TERMINATION_EVIDENCE",
        result.components().get(result.components().size() - 1).componentId());
    assertTrue(captured.get().contains("\"operation\":\"DERIVE_IDENTITY\""));
    assertTrue(captured.get().contains("\"markets\":{\"instrument-fill\":{\"snapshot\":{"));
    assertTrue(captured.get().contains("\"cleanMarkRaw\":10000"));
    assertTrue(captured.get().contains("\"impactState\":{"));
    assertTrue(captured.get().contains("\"configurationHash\":\""));
    assertEquals(113, SectorBourseNativeBridge.LIVE_OPERATION_DERIVE_RUNTIME_COMPOSITION_IDENTITY);
  }

  @Test
  void forwardsRecoveredPortfolioInitialStatesAndComponentIds() {
    AtomicReference<String> captured = new AtomicReference<String>();
    String hash = repeat('c');
    StarsectorRuntimeCompositionIdentityPortV1 port =
        new StarsectorRuntimeCompositionIdentityPortV1(
            request -> {
              captured.set(request);
              return recoveredResponse(hash);
            });
    FillStagedCommitMarketStateV1 market = FillStagedCommitTestFixture.validScenario().beforeMarket;
    String instrumentId = market.snapshot().instrumentId();
    RuntimeFillSnapshotV1 lane =
        new RuntimeFillSnapshotV1(
            Collections.singletonList(market),
            Collections.emptyList(),
            FillStagedCommitTestFixture.impactPolicy());
    RuntimeFillPortfolioSnapshotV1 portfolio =
        new RuntimeFillPortfolioSnapshotV1(
            instrumentId, Collections.singletonMap(instrumentId, lane));
    List<String> componentIds = Collections.singletonList("runtime-fixture/LEDGER");

    String result =
        port.recoverPortfolioCompositionHash(
            "runtime-fixture",
            new GenerationId("0000000001"),
            portfolio,
            FillStagedCommitTestFixture.impactPolicy(),
            reservationPolicy(),
            componentIds);

    assertEquals(hash, result);
    assertTrue(captured.get().contains("\"operation\":\"RECOVERED_PORTFOLIO\""));
    assertTrue(captured.get().contains("\"initialMarkets\":{\"instrument-fill\":{\"snapshot\":{"));
    assertTrue(captured.get().contains("\"componentIds\":[\"runtime-fixture/LEDGER\"]"));
  }

  @Test
  void invalidAndMalformedResponsesFailClosed() {
    StarsectorRuntimeCompositionIdentityPortV1 invalid =
        new StarsectorRuntimeCompositionIdentityPortV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"components\":null,"
                    + "\"compositionHash\":null,"
                    + "\"diagnosticCode\":\"SXB-RUNTIME-COMPOSITION-INPUT\"}");
    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> StarsectorRuntimeCompositionIdentityPortV1.parseDerivedResponse(invoke(invalid)));
    assertTrue(failure.getMessage().contains("SXB-RUNTIME-COMPOSITION-INPUT"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorRuntimeCompositionIdentityPortV1.parseDerivedResponse(
                recoveredResponse(repeat('d'))));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorRuntimeCompositionIdentityPortV1.parseDerivedResponse("{}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorRuntimeCompositionIdentityPortV1.parseRecoveredResponse(
                derivedResponse("runtime-fixture", repeat('e'))));
  }

  private static String invoke(StarsectorRuntimeCompositionIdentityPortV1 port) {
    FillStagedCommitMarketStateV1 market = FillStagedCommitTestFixture.validScenario().beforeMarket;
    String instrumentId = market.snapshot().instrumentId();
    return port.deriveRuntimeIdentity(
            "runtime-fixture",
            FillStagedCommitTestFixture.GENERATION,
            Collections.singletonMap(instrumentId, market),
            FillStagedCommitTestFixture.impactPolicy(),
            reservationPolicy(),
            new MarketRuntimeConfigurationV1(instrumentId, true, 1, true, false))
        .compositionHash();
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "runtime-reservation-v1",
        org.sectorbourse.contracts.market.RateBps.ofMinorUnits(0L),
        org.sectorbourse.contracts.market.RateBps.ofMinorUnits(0L),
        org.sectorbourse.contracts.market.RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static String derivedResponse(String runtimeId, String hash) {
    StringBuilder response = new StringBuilder();
    response.append("{\"schemaVersion\":1,\"status\":\"DERIVED\",\"components\":[");
    SessionRuntimeComponentV1[] components = SessionRuntimeComponentV1.values();
    for (int index = 0; index < components.length; index++) {
      if (index > 0) {
        response.append(',');
      }
      response.append("{\"componentName\":\"");
      response.append(components[index].name());
      response.append("\",\"componentId\":\"");
      response.append(runtimeId);
      response.append('/');
      response.append(components[index].name());
      response.append("\"}");
    }
    response.append("],\"compositionHash\":\"");
    response.append(hash);
    response.append("\",\"diagnosticCode\":null}");
    return response.toString();
  }

  private static String recoveredResponse(String hash) {
    return "{\"schemaVersion\":1,\"status\":\"RECOVERED\",\"components\":null,"
        + "\"compositionHash\":\""
        + hash
        + "\",\"diagnosticCode\":null}";
  }

  private static String repeat(char character) {
    StringBuilder value = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      value.append(character);
    }
    return value.toString();
  }
}
