/*
 * 测试职责：验证价格轴独立视口的锚点缩放、边界钳制和自动范围恢复。
 * 失败不变量：缩放不能把价格范围推出 Price raw 合法区间，且锚点价格应保持在鼠标纵向位置附近。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PriceChartPriceViewportV1Test {
  @BeforeAll
  static void installProjectionTransport() {
    PriceChartTestSupportV1.installRenderSeriesStub();
  }

  @Test
  void initialViewportKeepsTheAutomaticRange() {
    PriceChartPriceViewportV1 viewport = PriceChartPriceViewportV1.initial();
    PriceChartPriceViewportV1.RangeV1 range = viewport.apply(10_000L, 20_000L);

    assertTrue(viewport.isAutomatic());
    assertEquals(10_000L, range.minimum());
    assertEquals(20_000L, range.maximum());
  }

  @Test
  void zoomAtKeepsThePriceUnderThePointerStable() {
    PriceChartPriceViewportV1 viewport = PriceChartPriceViewportV1.initial();
    PriceChartPriceViewportV1.RangeV1 before = viewport.apply(10_000L, 20_000L);
    double anchorPrice = before.minimum() + before.span() * 0.25d;

    PriceChartPriceViewportV1 zoomed = viewport.zoomAt(0.25f, true, 10_000L, 20_000L);
    PriceChartPriceViewportV1.RangeV1 after = zoomed.apply(10_000L, 20_000L);
    double anchoredAfter = after.minimum() + after.span() * 0.25d;

    assertFalse(zoomed.isAutomatic());
    assertTrue(after.span() < before.span());
    assertTrue(Math.abs(anchoredAfter - anchorPrice) <= 1.0d);
  }

  @Test
  void zoomBoundsAlwaysStayInsideThePriceDomain() {
    PriceChartPriceViewportV1 viewport = PriceChartPriceViewportV1.initial();
    for (int index = 0; index < 40; index++) {
      viewport = viewport.zoomAt(0.0f, true, 1L, 2L);
      PriceChartPriceViewportV1.RangeV1 range = viewport.apply(1L, 2L);
      assertTrue(range.minimum() >= 1L);
      assertTrue(range.maximum() > range.minimum());
      assertTrue(range.maximum() <= org.sectorbourse.contracts.market.Price.MAX_RAW);
    }
    for (int index = 0; index < 40; index++) {
      viewport = viewport.zoomAt(1.0f, false, 1L, 2L);
      PriceChartPriceViewportV1.RangeV1 range = viewport.apply(1L, 2L);
      assertTrue(range.minimum() >= 1L);
      assertTrue(range.maximum() > range.minimum());
      assertTrue(range.maximum() <= org.sectorbourse.contracts.market.Price.MAX_RAW);
    }
    assertEquals(PriceChartPriceViewportV1.MIN_ZOOM, viewportZoom(viewport), 1.0e-9d);
    assertFalse(viewport.isAutomatic());
  }

  private static double viewportZoom(PriceChartPriceViewportV1 viewport) {
    PriceChartPriceViewportV1.RangeV1 range = viewport.apply(10_000L, 20_000L);
    return 10_000d / range.span();
  }
}
