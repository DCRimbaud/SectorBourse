/*
 * 测试职责：验证板块/公司排行浮层在大行集下的唯一滚动、底部行可达与关闭/选择顺序。
 * 失败诊断：先检查 ScrollView.contentHeight 与 scrollY，再检查 Table 行命中坐标及两个回调的调用顺序。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;

class MarketRankingOverlayPanelV1Test {
  @Test
  void fiveHundredCompanyRowsScrollToBottomAndSelectAfterDismissingOverlay() {
    List<MarketScreenerContentV1.ColumnV1> columns =
        Arrays.asList(
            new MarketScreenerContentV1.ColumnV1("公司", 0.44f, 160, UiTextAlignment.LEFT),
            new MarketScreenerContentV1.ColumnV1("行业", 0.16f, 90, UiTextAlignment.LEFT),
            new MarketScreenerContentV1.ColumnV1("最新价", 0.14f, 72, UiTextAlignment.RIGHT),
            new MarketScreenerContentV1.ColumnV1("周期涨跌", 0.14f, 78, UiTextAlignment.RIGHT),
            new MarketScreenerContentV1.ColumnV1("状态", 0.12f, 68, UiTextAlignment.LEFT));
    List<MarketScreenerContentV1.RowV1> rows = new ArrayList<MarketScreenerContentV1.RowV1>(500);
    for (int index = 0; index < 500; index++) {
      rows.add(
          new MarketScreenerContentV1.RowV1(
              "company-" + index,
              Arrays.asList(
                  "公司 " + index,
                  index == 499 ? "Research Services" : index % 2 == 0 ? "采矿" : "防务",
                  Integer.toString(1000 + index),
                  (index % 2 == 0 ? "+" : "-") + "1.20%",
                  "可交易"),
              index % 2 == 0
                  ? MarketScreenerContentV1.ToneV1.POSITIVE
                  : MarketScreenerContentV1.ToneV1.NEGATIVE));
    }
    List<String> selected = new ArrayList<String>();
    MarketScreenerContentV1 content =
        MarketScreenerContentV1.builder("列表", "热力图")
            .selectedView(MarketScreenerContentV1.ViewV1.HEATMAP, index -> {})
            .list("公司排行 · 周涨跌", columns, rows, "", (row, index) -> selected.add(row.rowId()))
            .build();
    AtomicInteger closeClicks = new AtomicInteger();
    AtomicInteger dismissBeforeSelection = new AtomicInteger();
    MarketRankingOverlayPanelV1 panel =
        new MarketRankingOverlayPanelV1(
            760,
            520,
            content,
            "关闭",
            closeClicks::incrementAndGet,
            dismissBeforeSelection::incrementAndGet);
    UiRoot root = new UiRoot(panel);
    for (UiNode target : panel.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(760f, 520f), context);
    root.paint(context);
    assertTrue(
        context.texts().stream().anyMatch(text -> text.contains("公司排行")),
        "ranking modal must render its persistent title even before scrolling");

    ScrollView scroll = panel.scrollView();
    Table table = panel.table();
    assertNotNull(scroll);
    assertNotNull(table);
    assertEquals(500, table.rows().size());
    assertTrue(
        table.rowHeights().get(499) > TradingWorkstationMetricsV1.TABLE_ROW_HEIGHT,
        "long industry labels must wrap instead of overflowing into the next column");
    assertTrue(
        scroll.contentHeight() > scroll.contentViewport().height() * 10f,
        "500-row ranking must stay in one vertically scrollable viewport");

    scroll.scrollTo(Integer.MAX_VALUE);
    assertTrue(scroll.scrollY() > 0);
    root.paint(context);
    assertTrue(
        context.texts().stream().anyMatch(text -> text.contains("公司 499")),
        "scrolling to the end must render the final company row");

    UiRect tableBounds = table.bounds();
    float lastRowY =
        tableBounds.y()
            + TradingWorkstationMetricsV1.TABLE_HEADER_HEIGHT
            + (499f + 0.5f) * TradingWorkstationMetricsV1.TABLE_ROW_HEIGHT;
    UiRect viewport = scroll.contentViewport();
    assertTrue(
        lastRowY >= viewport.y() && lastRowY <= viewport.bottom(),
        "last ranking row must be inside the scrolled viewport");
    click(root, tableBounds.x() + 80f, lastRowY);

    assertEquals(Collections.singletonList("company-499"), selected);
    assertEquals(1, dismissBeforeSelection.get());
    assertEquals(0, closeClicks.get(), "row selection uses the no-refresh dismissal path");

    UiRect close = panel.closeButton().bounds();
    click(root, close.x() + close.width() * 0.5f, close.y() + close.height() * 0.5f);
    assertEquals(1, closeClicks.get());
  }

  @Test
  void shortSectorRankingShrinksInsteadOfLeavingLargeBlankArea() {
    int compact = MarketRankingOverlayPanelV1.heightFor(1080f, 12);
    int longList = MarketRankingOverlayPanelV1.heightFor(1080f, 500);
    assertTrue(compact < longList);
    assertTrue(compact <= 500, "a dozen sector rows should not open at full company-list height");
  }

  private static void click(UiRoot root, float x, float y) {
    root.dispatchInput(UiInputEventV1.pointerDown(x, y, 0));
    root.dispatchInput(UiInputEventV1.pointerUp(x, y, 0));
  }
}
