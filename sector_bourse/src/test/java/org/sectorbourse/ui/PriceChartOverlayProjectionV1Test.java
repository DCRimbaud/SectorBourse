/*
 * 测试职责：锁定图表覆盖层的同标的过滤、历史窗口、线/标记约束和稳定排序。
 * 边界：全部使用不可变价格输入，不访问游戏、UI、订单仓库或持久化。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PriceChartOverlayProjectionV1Test {
  @BeforeAll
  static void installProjectionTransport() {
    PriceChartTestSupportV1.installRenderSeriesStub();
  }

  @Test
  void filtersOtherInstrumentsAndStaleFills() {
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays =
        PriceChartOverlayProjectionV1.project(
            "eq.current",
            10L,
            100L,
            Arrays.asList(
                input(
                    "eq.current",
                    PriceChartOverlayProjectionV1.Kind.CURRENT_PRICE,
                    100L,
                    -1L,
                    -1L,
                    "mark"),
                input(
                    "eq.other",
                    PriceChartOverlayProjectionV1.Kind.LIMIT_BUY,
                    90L,
                    -1L,
                    -1L,
                    "other"),
                input(
                    "eq.current",
                    PriceChartOverlayProjectionV1.Kind.BUY_FILL,
                    95L,
                    10L,
                    99L,
                    "fill-new"),
                input(
                    "eq.current",
                    PriceChartOverlayProjectionV1.Kind.SELL_FILL,
                    96L,
                    9L,
                    99L,
                    "fill-old")));

    assertEquals(3, overlays.size());
    assertEquals("mark", overlays.get(0).sourceId());
    assertEquals("fill-new", overlays.get(1).sourceId());
    assertEquals(10L, overlays.get(1).dayId());
    assertEquals("fill-old", overlays.get(2).sourceId());
    assertEquals(9L, overlays.get(2).dayId());
  }

  @Test
  void ordersAndPositionLinesSortBeforeMarkersByKindAgePriceAndIdentity() {
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays =
        PriceChartOverlayProjectionV1.project(
            "eq.current",
            1L,
            20L,
            Arrays.asList(
                input(
                    "eq.current", PriceChartOverlayProjectionV1.Kind.BUY_FILL, 101L, 1L, 20L, "b"),
                input(
                    "eq.current", PriceChartOverlayProjectionV1.Kind.BUY_FILL, 100L, 1L, 19L, "a"),
                input(
                    "eq.current",
                    PriceChartOverlayProjectionV1.Kind.LIMIT_SELL,
                    120L,
                    -1L,
                    -1L,
                    "sell"),
                input(
                    "eq.current",
                    PriceChartOverlayProjectionV1.Kind.LIMIT_BUY,
                    90L,
                    -1L,
                    -1L,
                    "buy"),
                input(
                    "eq.current",
                    PriceChartOverlayProjectionV1.Kind.CURRENT_PRICE,
                    105L,
                    -1L,
                    -1L,
                    "mark")));

    assertEquals(
        Arrays.asList("mark", "buy", "sell", "a", "b"),
        Arrays.asList(
            overlays.get(0).sourceId(),
            overlays.get(1).sourceId(),
            overlays.get(2).sourceId(),
            overlays.get(3).sourceId(),
            overlays.get(4).sourceId()));
    assertFalse(overlays.get(0).ageTicks().isPresent());
    assertTrue(overlays.get(4).ageTicks().isPresent());
  }

  @Test
  void invalidHistoryAndLineTicksFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartOverlayProjectionV1.project(
                "eq.current",
                -1L,
                10L,
                java.util.Collections.<PriceChartOverlayProjectionV1.InputV1>emptyList()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PriceChartOverlayProjectionV1.project(
                "eq.current",
                10L,
                10L,
                Arrays.asList(
                    input(
                        "eq.current",
                        PriceChartOverlayProjectionV1.Kind.LIMIT_BUY,
                        100L,
                        -1L,
                        10L,
                        "bad-line"))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new PriceChartOverlayProjectionV1.InputV1(
                "eq.current",
                PriceChartOverlayProjectionV1.Kind.CURRENT_PRICE,
                1L,
                -1L,
                -2L,
                "bad-tick"));
  }

  private static PriceChartOverlayProjectionV1.InputV1 input(
      String instrumentId,
      PriceChartOverlayProjectionV1.Kind kind,
      long rawPrice,
      long dayId,
      long tick,
      String sourceId) {
    return new PriceChartOverlayProjectionV1.InputV1(
        instrumentId, kind, rawPrice, dayId, tick, sourceId);
  }
}
