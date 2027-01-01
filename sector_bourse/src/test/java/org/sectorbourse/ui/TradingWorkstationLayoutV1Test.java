/*
 * 职责：验证紧凑与宽屏工作台区域正尺寸、有序且不重叠。
 * 失败诊断：优先检查最小视口拒绝、中央区宽度和交易票据边界。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TradingWorkstationLayoutV1Test {
  @Test
  void compactLayoutKeepsTradingPanesPositiveAndOrdered() {
    TradingWorkstationLayoutV1 layout = TradingWorkstationLayoutV1.resolve(1170f, 700f);

    assertPositive(layout.marketWatch());
    assertPositive(layout.quote());
    assertPositive(layout.chart());
    assertPositive(layout.ticket());
    assertTrue(layout.marketWatch().right() <= layout.quote().x());
    assertTrue(layout.quote().right() <= layout.ticket().x());
    assertEquals(
        layout.windowHeight() - TradingWorkstationLayoutV1.GUTTER, layout.chart().bottom(), 0.001f);
  }

  @Test
  void wideLayoutGivesMoreSpaceToTheCenterWithoutOverlap() {
    TradingWorkstationLayoutV1 compact = TradingWorkstationLayoutV1.resolve(1170f, 700f);
    TradingWorkstationLayoutV1 wide = TradingWorkstationLayoutV1.resolve(1920f, 1000f);

    assertTrue(wide.quote().width() > compact.quote().width());
    assertTrue(wide.chart().height() > compact.chart().height());
    assertTrue(wide.marketWatch().right() < wide.quote().x());
    assertTrue(wide.quote().right() < wide.ticket().x());
  }

  @Test
  void legacyBlotterFlagNoLongerChangesTheLayout() {
    TradingWorkstationLayoutV1 expanded = TradingWorkstationLayoutV1.resolve(1366f, 768f, true);
    TradingWorkstationLayoutV1 compact = TradingWorkstationLayoutV1.resolve(1366f, 768f, false);

    assertNonOverlapping(compact);
    assertNonOverlapping(expanded);
    assertEquals(compact.chart().height(), expanded.chart().height(), 0.001f);
    assertEquals(compact.ticket().height(), expanded.ticket().height(), 0.001f);
  }

  @Test
  void auxiliaryPaneIsHiddenWhenTicketHasNoRoom() {
    TradingWorkstationLayoutV1 compact = TradingWorkstationLayoutV1.resolve(1170f, 700f, false);
    TradingWorkstationLayoutV1 roomy = TradingWorkstationLayoutV1.resolve(1366f, 768f, false);

    assertFalse(compact.ticket().secondaryBelow(560f, 100f).isPresent());
    assertTrue(roomy.ticket().secondaryBelow(560f, 100f).isPresent());
    assertTrue(roomy.ticket().secondaryBelow(560f, 100f).get().bottom() <= roomy.ticket().bottom());
  }

  @Test
  void detailedQuoteKeepsChartDominantOnCommonViewports() {
    int[][] viewports = {
      {1280, 960},
      {1280, 1024},
      {1280, 1440},
      {1366, 768},
      {1440, 900},
      {1680, 1050},
      {1920, 1080},
      {2560, 1440}
    };
    for (int[] viewport : viewports) {
      int width = viewport[0];
      int height = viewport[1];
      TradingWorkstationLayoutV1 base =
          TradingWorkstationLayoutV1.resolve(width, height, false, false);
      TradingWorkstationLayoutV1 detailed =
          TradingWorkstationLayoutV1.resolve(width, height, false, true);

      assertNonOverlapping(detailed);
      assertTrue(detailed.quote().height() > base.quote().height());
      assertTrue(detailed.quote().height() <= 56f);
      assertTrue(
          detailed.chart().height() >= height * 0.72f,
          "chart below 72% with detailed quote at " + width + "x" + height);
    }
  }

  @Test
  void pageCanHideMarketWatchAndReclaimItsWidth() {
    TradingWorkstationLayoutV1 withMarket =
        TradingWorkstationLayoutV1.resolve(1920f, 1000f, false, true, true);
    TradingWorkstationLayoutV1 withoutMarket =
        TradingWorkstationLayoutV1.resolve(1920f, 1000f, false, true, false);

    assertEquals(0f, withoutMarket.marketWatch().width());
    assertEquals(0f, withoutMarket.quote().x());
    assertTrue(withoutMarket.quote().width() > withMarket.quote().width());
    assertTrue(withoutMarket.chart().width() > withMarket.chart().width());
    assertTrue(withoutMarket.quote().right() <= withoutMarket.ticket().x());
    assertNonOverlapping(withoutMarket);
  }

  @Test
  void marketLayoutWithoutOverviewAndInspectorGivesWholeCenterToHeatmap() {
    TradingWorkstationLayoutV1 layout =
        TradingWorkstationLayoutV1.resolve(1920f, 1080f, false, false, true, false, false);

    assertEquals(0f, layout.quote().height(), 0.001f);
    assertEquals(0f, layout.ticket().width(), 0.001f);
    assertEquals(
        TradingWorkstationLayoutV1.HEADER_HEIGHT + TradingWorkstationLayoutV1.GUTTER,
        layout.chart().y(),
        0.001f);
    assertEquals(layout.marketWatch().bottom(), layout.chart().bottom(), 0.001f);
    assertEquals(
        layout.header().width() - layout.marketWatch().width() - TradingWorkstationLayoutV1.GUTTER,
        layout.chart().width(),
        0.001f);
    assertTrue(layout.marketWatch().right() <= layout.chart().x());
  }

  @Test
  void compactInspectorCanCollapseWithoutOverlappingTheExpandedCenter() {
    TradingWorkstationLayoutV1 open =
        TradingWorkstationLayoutV1.resolve(1366f, 768f, false, false, true, true);
    TradingWorkstationLayoutV1 closed =
        TradingWorkstationLayoutV1.resolve(1366f, 768f, false, false, true, false);

    assertEquals(0f, closed.ticket().width());
    assertEquals(closed.header().width(), closed.ticket().x());
    assertTrue(closed.chart().width() > open.chart().width());
    assertTrue(closed.chart().right() <= closed.ticket().x());
    assertTrue(closed.quote().right() <= closed.ticket().x());
    assertTrue(closed.marketWatch().right() <= closed.quote().x());
  }

  @Test
  void companyPageKeepsSelectableContextListAtCommonViewport() {
    TradingWorkstationLayoutV1 layout =
        TradingWorkstationLayoutV1.resolve(1366f, 768f, false, false, true);

    assertNonOverlapping(layout);
    assertTrue(layout.marketWatch().width() >= 200f);
    assertTrue(layout.quote().width() >= 800f);
    assertTrue(layout.ticket().width() >= 270f);
  }

  @Test
  void unsupportedViewportIsRejected() {
    assertThrows(
        IllegalArgumentException.class, () -> TradingWorkstationLayoutV1.resolve(1169f, 700f));
    assertThrows(
        IllegalArgumentException.class, () -> TradingWorkstationLayoutV1.resolve(1170f, 699f));
    assertThrows(
        IllegalArgumentException.class, () -> TradingWorkstationLayoutV1.resolve(Float.NaN, 700f));
  }

  @Test
  void commonResolutionsKeepChartDominantAndTicketUsable() {
    int[][] viewports = {
      {1170, 700},
      {1280, 720},
      {1280, 960},
      {1280, 1024},
      {1280, 1440},
      {1366, 768},
      {1440, 900},
      {1600, 900},
      {1680, 1050},
      {1920, 1080},
      {2560, 1440},
      {3440, 1440},
      {3840, 2160}
    };
    for (int[] viewport : viewports) {
      float width = viewport[0];
      float height = viewport[1];
      TradingWorkstationLayoutV1 layout = TradingWorkstationLayoutV1.resolve(width, height);

      assertNonOverlapping(layout);
      assertTrue(
          layout.chart().width() >= width * 0.4f,
          "chart width below 40% at " + viewport[0] + "x" + viewport[1]);
      assertTrue(
          layout.chart().height() >= height * 0.44f,
          "chart height below 44% at " + viewport[0] + "x" + viewport[1]);
      assertTrue(
          layout.ticket().width() >= width * 0.20f,
          "ticket below canonical ratio at " + viewport[0] + "x" + viewport[1]);
    }
  }

  @Test
  void chartFirstDenseProfileMeets1366WidthAndPrimaryPlotBudget() {
    TradingWorkstationLayoutV1 layout =
        TradingWorkstationLayoutV1.resolve(1366f, 768f, false, false, true, true);
    PriceChartVerticalBudgetV1 budget =
        PriceChartVerticalBudgetV1.resolve(layout.chart().height(), true, true);

    assertTrue(layout.chart().width() >= 1366f * 0.58f);
    assertTrue(layout.chart().height() >= 585f);
    assertTrue(budget.primaryPlotHeight() >= 260f);
    // 顶栏为两行 18px 行业行情及可读时间/资金卡预留 58px，主图预算仍由下方断言守住。
    assertEquals(58f, layout.header().height());
    assertEquals(52f, layout.quote().height());
    assertEquals(768f - TradingWorkstationLayoutV1.GUTTER, layout.chart().bottom(), 0.001f);
    assertTrue(layout.navigation().y() >= layout.header().y());
    assertTrue(layout.navigation().bottom() <= layout.header().bottom());
  }

  @Test
  void canonical1920MasterShellKeepsDenseChartBudget() {
    TradingWorkstationLayoutV1.Bounds window =
        TradingWorkstationLayoutV1.centeredWindow(1920f, 1080f);
    TradingWorkstationLayoutV1 layout =
        TradingWorkstationLayoutV1.resolve(
            window.width(), window.height(), false, true, true, true);
    PriceChartVerticalBudgetV1 budget =
        PriceChartVerticalBudgetV1.resolve(layout.chart().height(), true, true);

    assertEquals(77f, window.x(), 0.0001f);
    assertEquals(43f, window.y(), 0.0001f);
    assertEquals(1766f, window.width(), 0.0001f);
    assertEquals(994f, window.height(), 0.0001f);
    assertTrue(layout.chart().width() >= window.width() * 0.60f);
    assertTrue(layout.chart().height() >= 850f);
    assertTrue(budget.primaryPlotHeight() >= 550f);
    assertEquals(window.width() * 400f / 1920f, layout.ticket().width(), 1f);
  }

  @Test
  void centeredWindowMatchesRuntimeMarginsAndCapsAcrossResolutions() {
    TradingWorkstationLayoutV1.Bounds small =
        TradingWorkstationLayoutV1.centeredWindow(1366f, 768f);
    assertEquals(55f, small.x(), 0.0001f);
    assertEquals(31f, small.y(), 0.0001f);
    assertEquals(1256f, small.width(), 0.0001f);
    assertEquals(707f, small.height(), 0.0001f);

    TradingWorkstationLayoutV1.Bounds large =
        TradingWorkstationLayoutV1.centeredWindow(2560f, 1440f);
    assertEquals(103f, large.x(), 0.0001f);
    assertEquals(58f, large.y(), 0.0001f);
    assertEquals(2355f, large.width(), 0.0001f);
    assertEquals(1325f, large.height(), 0.0001f);

    TradingWorkstationLayoutV1.Bounds shortViewport =
        TradingWorkstationLayoutV1.centeredWindow(1920f, 1014f);
    assertEquals(1658f, shortViewport.width(), 0.0001f);
    assertEquals(933f, shortViewport.height(), 0.0001f);
    assertEquals(131f, shortViewport.x(), 0.0001f);
    assertEquals(41f, shortViewport.y(), 0.0001f);
  }

  @Test
  void uniformScaleMapsEveryResolutionToTheSameMasterCanvas() {
    assertEquals(1f, TradingWorkstationLayoutV1.uniformScaleFor(1920f, 1080f), 0.000001f);
    assertEquals(0.6541667f, TradingWorkstationLayoutV1.uniformScaleFor(1256f, 707f), 0.00001f);
    assertEquals(0.6479167f, TradingWorkstationLayoutV1.uniformScaleFor(1244f, 700f), 0.00001f);
  }

  private static void assertNonOverlapping(TradingWorkstationLayoutV1 layout) {
    assertPositive(layout.header());
    assertPositive(layout.navigation());
    if (layout.marketWatch().width() > 0f) {
      assertPositive(layout.marketWatch());
    } else {
      assertEquals(0f, layout.marketWatch().width());
      assertEquals(0f, layout.marketWatch().x());
    }
    assertPositive(layout.quote());
    assertPositive(layout.chart());
    assertPositive(layout.ticket());
    assertTrue(layout.navigation().x() >= layout.header().x());
    assertTrue(layout.navigation().right() <= layout.header().right());
    assertTrue(layout.navigation().y() >= layout.header().y());
    assertTrue(layout.navigation().bottom() <= layout.header().bottom());
    assertEquals(
        TradingWorkstationLayoutV1.GUTTER, layout.quote().y() - layout.header().bottom(), 0.001f);
    assertTrue(layout.marketWatch().y() >= layout.quote().y());
    assertTrue(layout.marketWatch().right() <= layout.quote().x());
    assertTrue(layout.quote().right() <= layout.ticket().x());
    assertEquals(
        layout.windowHeight() - TradingWorkstationLayoutV1.GUTTER, layout.chart().bottom(), 0.001f);
    assertEquals(
        layout.windowHeight() - TradingWorkstationLayoutV1.GUTTER,
        layout.ticket().bottom(),
        0.001f);
  }

  private static void assertPositive(TradingWorkstationLayoutV1.Bounds bounds) {
    assertTrue(bounds.width() > 0f);
    assertTrue(bounds.height() > 0f);
  }
}
