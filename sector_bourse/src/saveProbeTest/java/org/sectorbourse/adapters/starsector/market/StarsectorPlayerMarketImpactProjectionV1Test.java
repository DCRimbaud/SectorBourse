/*
 * 职责：验证市场冲击开盘投影端口的 typed 请求映射、结果校验和 fail-closed 行为。
 * 边界：使用内存 ImpactState 和生成 DTO，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.RateBps;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp069ProjectPlayerMarketImpactRequestV1T;
import sxb.protocol.SxbOp069ProjectPlayerMarketImpactResultV1T;

class StarsectorPlayerMarketImpactProjectionV1Test {
  @Test
  void serializesInventoryPressureAndProjectsRawAndWholeBps() {
    AtomicReference<SxbOp069ProjectPlayerMarketImpactRequestV1T> captured =
        new AtomicReference<SxbOp069ProjectPlayerMarketImpactRequestV1T>();
    StarsectorPlayerMarketImpactProjectionV1 projection =
        new StarsectorPlayerMarketImpactProjectionV1(
            request -> {
              captured.set(request);
              return result(true, 370_000L, true, 37L);
            });

    assertEquals(370_000L, projection.openPriceMoveRawBps(impact()));
    assertEquals(370_000L, captured.get().getInventoryPressureBpsMinorUnits());
    assertEquals(37L, projection.openPriceMoveBps(impact()));
    assertEquals(69, LiveOperation.PROJECT_PLAYER_MARKET_IMPACT);
  }

  @Test
  void rejectsInvalidOrMalformedResponses() {
    StarsectorPlayerMarketImpactProjectionV1 malformed =
        new StarsectorPlayerMarketImpactProjectionV1(request -> result(true, 370_000L, false, 0L));
    assertThrows(IllegalStateException.class, () -> malformed.openPriceMoveBps(impact()));
    ResponseEnvelopeV1T invalid = new ResponseEnvelopeV1T();
    invalid.setStatus(LiveStatus.INVALID_INPUT);
    invalid.setDiagnosticCode("SXB-MARKET-IMPACT-INPUT");
    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> LiveRuntimeTypedOperationV1.requireStatus(invalid, LiveStatus.PROJECTED));
    assertEquals("SXB-MARKET-IMPACT-INPUT", failure.getMessage());
    ResponseEnvelopeV1T unexpected = new ResponseEnvelopeV1T();
    unexpected.setStatus(LiveStatus.REJECTED);
    assertThrows(
        IllegalStateException.class,
        () -> LiveRuntimeTypedOperationV1.requireStatus(unexpected, LiveStatus.PROJECTED));
  }

  private static SxbOp069ProjectPlayerMarketImpactResultV1T result(
      boolean hasRaw, long raw, boolean hasWhole, long whole) {
    SxbOp069ProjectPlayerMarketImpactResultV1T result =
        new SxbOp069ProjectPlayerMarketImpactResultV1T();
    result.setHasOpenPriceMoveRawBps(hasRaw);
    result.setOpenPriceMoveRawBps(raw);
    result.setHasOpenPriceMoveBps(hasWhole);
    result.setOpenPriceMoveBps(whole);
    return result;
  }

  private static ImpactState impact() {
    return ImpactState.fromAuthoritativeFields(
        1,
        1,
        "equity:aaa",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(1_000_000L),
        RateBps.ofMinorUnits(370_000L),
        RateBps.ofMinorUnits(1_000_000L),
        Optional.<String>empty(),
        Optional.<String>empty(),
        0L,
        0L,
        "market-math-v1",
        1L,
        repeat('a'));
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    java.util.Arrays.fill(characters, value);
    return new String(characters);
  }
}
