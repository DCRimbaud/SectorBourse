/*
 * 职责：验证 K 线横向步长、中心点和实体宽度的像素边界。
 * 输入输出：标准视口宽度与可见点数产生确定几何，非法输入 fail closed。
 * 边界：不加载 GL，不验证颜色、裁剪或鼠标输入。
 * 失败语义：中心错位、实体超出上下限或非法参数未拒绝都会使测试失败。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PriceChartBarGeometryV1Test {
  @Test
  void centersEveryBarInsideTheVisibleWindow() {
    float width = 480f;
    int count = PriceChartViewportV1.DEFAULT_VISIBLE_POINTS;

    assertEquals(4f, PriceChartBarGeometryV1.spacing(width, count), 0.0001f);
    assertEquals(2f, PriceChartBarGeometryV1.centerX(0f, width, count, 0), 0.0001f);
    assertEquals(478f, PriceChartBarGeometryV1.centerX(0f, width, count, count - 1), 0.0001f);
  }

  @Test
  void candleWidthReducesNormalAndLargeViewportGaps() {
    float compactSpacing = PriceChartBarGeometryV1.spacing(480f, 80);
    float compactBody = PriceChartBarGeometryV1.candleBodyWidth(compactSpacing);
    assertEquals(2.52f, compactBody, 0.0001f);
    assertEquals(3.48f, compactSpacing - compactBody, 0.0001f);

    float desktopBody = PriceChartBarGeometryV1.candleBodyWidth(12f);
    assertEquals(5.04f, desktopBody, 0.0001f);
    assertEquals(6.96f, 12f - desktopBody, 0.0001f);
    assertEquals(
        PriceChartBarGeometryV1.MAX_CANDLE_BODY_WIDTH,
        PriceChartBarGeometryV1.candleBodyWidth(120f),
        0.0001f);
    float zoomedSpacing =
        PriceChartBarGeometryV1.spacing(800f, PriceChartViewportV1.MIN_VISIBLE_POINTS);
    float zoomedBody = PriceChartBarGeometryV1.candleBodyWidth(zoomedSpacing);
    assertEquals(PriceChartBarGeometryV1.MAX_BAR_SPACING, zoomedSpacing, 0.0001f);
    assertTrue(zoomedBody <= PriceChartBarGeometryV1.MAX_CANDLE_BODY_WIDTH);
    assertTrue(zoomedSpacing - zoomedBody > zoomedSpacing * 0.5f);
  }

  @Test
  void volumeBarsUseTheSameSpacingWithASlightlyLargerGap() {
    assertEquals(2.16f, PriceChartBarGeometryV1.volumeBarWidth(6f), 0.0001f);
    assertEquals(
        PriceChartBarGeometryV1.MAX_VOLUME_BAR_WIDTH,
        PriceChartBarGeometryV1.volumeBarWidth(120f),
        0.0001f);
  }

  @Test
  void shortHistoryKeepsReferenceDensityAndAlignsToTheLatestEdge() {
    float width = 1100f;
    int count = 11;
    float spacing = PriceChartBarGeometryV1.spacing(width, count);

    assertEquals(PriceChartBarGeometryV1.MAX_BAR_SPACING, spacing, 0.0001f);
    assertEquals(440f, spacing * count, 0.0001f);
    assertEquals(680f, PriceChartBarGeometryV1.centerX(0f, width, count, 0), 0.0001f);
    assertEquals(1080f, PriceChartBarGeometryV1.centerX(0f, width, count, count - 1), 0.0001f);
    assertTrue(PriceChartBarGeometryV1.candleBodyWidth(spacing) <= 18f);
  }

  @Test
  void longHistoryFillsTheWindowWithDenseButDistinctBodies() {
    float width = 1100f;
    int count = PriceChartViewportV1.DEFAULT_VISIBLE_POINTS;
    float spacing = PriceChartBarGeometryV1.spacing(width, count);
    float body = PriceChartBarGeometryV1.candleBodyWidth(spacing);

    assertEquals(width, spacing * count, 0.001f);
    assertTrue(body > PriceChartBarGeometryV1.MIN_CANDLE_BODY_WIDTH);
    assertTrue(spacing - body > body);
  }

  @Test
  void invalidGeometryFailsClosed() {
    assertThrows(IllegalArgumentException.class, () -> PriceChartBarGeometryV1.spacing(0f, 80));
    assertThrows(
        IllegalArgumentException.class, () -> PriceChartBarGeometryV1.spacing(Float.NaN, 80));
    assertThrows(IllegalArgumentException.class, () -> PriceChartBarGeometryV1.spacing(480f, 0));
    assertThrows(
        IllegalArgumentException.class, () -> PriceChartBarGeometryV1.centerX(0f, 480f, 80, -1));
    assertThrows(IllegalArgumentException.class, () -> PriceChartBarGeometryV1.candleBodyWidth(0f));
  }

  @Test
  void candleAndOverlayCentersStayInsideEverySupportedChartWidth() {
    int[][] viewports = {
      {1280, 720}, {1366, 768}, {1440, 900}, {1680, 1050}, {1920, 1080}, {2560, 1440}
    };
    int count = PriceChartViewportV1.DEFAULT_VISIBLE_POINTS;
    for (int[] viewport : viewports) {
      TradingWorkstationLayoutV1 layout =
          TradingWorkstationLayoutV1.resolve(viewport[0], viewport[1], true, false, false, true);
      float width = layout.chart().width();
      float spacing = PriceChartBarGeometryV1.spacing(width, count);
      float body = PriceChartBarGeometryV1.candleBodyWidth(spacing);
      float first = PriceChartBarGeometryV1.centerX(0f, width, count, 0);
      float last = PriceChartBarGeometryV1.centerX(0f, width, count, count - 1);
      assertTrue(spacing > 0f);
      assertTrue(body > 0f && body <= spacing);
      assertTrue(first > 0f && first + body * 0.5f <= width);
      assertTrue(last > 0f && last + body * 0.5f <= width);
    }
  }
}
