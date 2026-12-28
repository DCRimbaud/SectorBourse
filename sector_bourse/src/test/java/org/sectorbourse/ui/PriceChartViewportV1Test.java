/*
 * 测试职责：验证图表视口在空数据、缩放、平移、追加数据和缩短数据时的确定性边界。
 * 失败不变量：范围不得越界；回看历史不得被新 tick 强制拉回最新；最小缩放不得低于 20 点。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PriceChartViewportV1Test {
  @BeforeAll
  static void installProjectionTransport() {
    PriceChartTestSupportV1.installRenderSeriesStub();
  }

  @Test
  void emptySeriesHasZeroWindow() {
    PriceChartViewportV1 viewport = PriceChartViewportV1.initial(0);

    assertEquals(0, viewport.visiblePointCount());
    assertEquals(0, viewport.startIndex());
    assertEquals(0, viewport.endExclusive());
    assertTrue(viewport.isAtLatest());
    assertFalse(viewport.canPanOlder());
    assertFalse(viewport.canZoomIn());
  }

  @Test
  void initialWindowClampsToAvailablePointsAndLatestEdge() {
    PriceChartViewportV1 viewport = PriceChartViewportV1.initial(12);

    assertEquals(12, viewport.visiblePointCount());
    assertEquals(PriceChartViewportV1.DEFAULT_VISIBLE_POINTS, viewport.configuredVisiblePoints());
    assertEquals(0, viewport.startIndex());
    assertEquals(12, viewport.endExclusive());
    assertTrue(viewport.isAtLatest());

    PriceChartViewportV1 wide = PriceChartViewportV1.create(120, 40);
    assertEquals(80, wide.startIndex());
    assertEquals(120, wide.endExclusive());
  }

  @Test
  void growingSeriesExpandsTowardConfiguredWindowInsteadOfStickingAtInitialCount() {
    PriceChartViewportV1 viewport = PriceChartViewportV1.initial(3);
    viewport = viewport.withTotalPoints(10);
    assertEquals(10, viewport.visiblePointCount());

    viewport = viewport.withTotalPoints(120);
    assertEquals(PriceChartViewportV1.DEFAULT_VISIBLE_POINTS, viewport.visiblePointCount());
    assertEquals(120 - PriceChartViewportV1.DEFAULT_VISIBLE_POINTS, viewport.startIndex());
    assertEquals(120, viewport.endExclusive());
  }

  @Test
  void zoomStopsAtReadableMinimumAndFullSeriesMaximum() {
    PriceChartViewportV1 viewport = PriceChartViewportV1.create(120, 16);
    while (viewport.canZoomIn()) {
      viewport = viewport.zoomIn();
    }
    assertEquals(PriceChartViewportV1.MIN_VISIBLE_POINTS, viewport.visiblePointCount());

    while (viewport.canZoomOut()) {
      viewport = viewport.zoomOut();
    }
    assertEquals(120, viewport.visiblePointCount());
    assertEquals(0, viewport.startIndex());
  }

  @Test
  void zoomAtPreservesTheCandleUnderThePointer() {
    PriceChartViewportV1 viewport = PriceChartViewportV1.create(120, 40);
    PriceChartViewportV1 zoomed = viewport.zoomAt(0.25f, true);

    assertEquals(36, zoomed.visiblePointCount());
    assertEquals(81, zoomed.startIndex());
    assertEquals(117, zoomed.endExclusive());

    PriceChartViewportV1 rightEdge = viewport.zoomAt(1f, true);
    assertEquals(36, rightEdge.visiblePointCount());
    assertEquals(84, rightEdge.startIndex());
    assertTrue(rightEdge.isAtLatest());
  }

  @Test
  void oneWheelStepChangesVisibleCountByAboutTenPercent() {
    PriceChartViewportV1 viewport = PriceChartViewportV1.create(120, 80);

    PriceChartViewportV1 zoomedIn = viewport.zoomIn();
    assertEquals(72, zoomedIn.visiblePointCount());

    PriceChartViewportV1 zoomedOut = zoomedIn.zoomOut();
    assertTrue(zoomedOut.visiblePointCount() >= 78);
    assertTrue(zoomedOut.visiblePointCount() <= 80);
  }

  @Test
  void panClampsAtBothSeriesEdges() {
    PriceChartViewportV1 viewport = PriceChartViewportV1.create(120, 40);
    assertEquals(120, viewport.endExclusive());

    PriceChartViewportV1 older = viewport.panOlder(500);
    assertEquals(40, older.endExclusive());
    assertEquals(0, older.startIndex());
    assertFalse(older.canPanOlder());

    PriceChartViewportV1 newer = older.panNewer(500);
    assertEquals(120, newer.endExclusive());
    assertEquals(80, newer.startIndex());
    assertTrue(newer.isAtLatest());
  }

  @Test
  void appendingDataFollowsLatestOnlyWhenAlreadyAtLatest() {
    PriceChartViewportV1 following = PriceChartViewportV1.create(60, 20);
    PriceChartViewportV1 appended = following.withTotalPoints(61);
    assertEquals(61, appended.endExclusive());
    assertEquals(41, appended.startIndex());

    PriceChartViewportV1 historical = following.panOlder(10);
    PriceChartViewportV1 historicalAppended = historical.withTotalPoints(61);
    assertEquals(historical.endExclusive(), historicalAppended.endExclusive());
    assertFalse(historicalAppended.isAtLatest());

    PriceChartViewportV1 followed = historicalAppended.followLatest();
    assertEquals(61, followed.endExclusive());
    assertTrue(followed.isAtLatest());
  }

  @Test
  void shorteningDataClampsWindowBackInsideSeries() {
    PriceChartViewportV1 viewport = PriceChartViewportV1.create(120, 40).panOlder(20);
    PriceChartViewportV1 shortened = viewport.withTotalPoints(50);

    assertEquals(50, shortened.totalPoints());
    assertTrue(shortened.startIndex() >= 0);
    assertTrue(shortened.endExclusive() <= 50);
    assertTrue(shortened.visiblePointCount() <= 50);
  }

  @Test
  void invalidInputsFailClosed() {
    assertThrows(IllegalArgumentException.class, () -> PriceChartViewportV1.initial(-1));
    assertThrows(IllegalArgumentException.class, () -> PriceChartViewportV1.create(10, 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> assertTrue(PriceChartViewportV1.initial(10).withTotalPoints(-1).totalPoints() >= 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> PriceChartViewportV1.initial(10).zoomAt(Float.NaN, true));
  }

  @Test
  void periodResetKeepsIntradayAtMinimumWindow() {
    assertEquals(
        PriceChartViewportV1.MIN_VISIBLE_POINTS,
        PriceChartPeriodV1.TICK.defaultVisiblePointCount());
    assertEquals(
        PriceChartViewportV1.DEFAULT_VISIBLE_POINTS,
        PriceChartPeriodV1.DAY.defaultVisiblePointCount());
    assertEquals(
        PriceChartViewportV1.MIN_VISIBLE_POINTS,
        PriceChartViewportV1.create(60, PriceChartPeriodV1.TICK.defaultVisiblePointCount())
            .visiblePointCount());
  }
}
