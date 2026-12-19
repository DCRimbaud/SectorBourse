/*
 * 测试职责：验证行情页共享列表/板块热度视图的测量、动作、分页、tile 命中和键盘切换。
 * 失败诊断：先检查内容规格构造校验，再检查 retained bounds、hitTest 与回调次数。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MarketScreenerViewTest {
  @Test
  void listViewSharesToolbarTableAndPagerHitTargets() {
    AtomicInteger actionClicks = new AtomicInteger();
    AtomicInteger nextClicks = new AtomicInteger();
    AtomicInteger selectedTab = new AtomicInteger(-1);
    List<MarketScreenerContentV1.ActionV1> toolbar =
        Arrays.asList(
            new MarketScreenerContentV1.ActionV1(
                "sort-change", "涨跌", true, true, actionClicks::incrementAndGet),
            new MarketScreenerContentV1.ActionV1(
                "sort-cap", "市值", true, false, actionClicks::incrementAndGet));
    MarketScreenerContentV1 content =
        MarketScreenerContentV1.builder("列表", "板块热度")
            .selectedView(MarketScreenerContentV1.ViewV1.LIST, selectedTab::set)
            .toolbar(toolbar)
            .summary("82 家上市公司   51 上涨   27 下跌   4 平盘", "板块表现 采矿 +0.70%")
            .list(
                "行情列表",
                Arrays.asList(
                    new MarketScreenerContentV1.ColumnV1("公司", 0.5f, 120, UiTextAlignment.LEFT),
                    new MarketScreenerContentV1.ColumnV1("周期涨跌", 0.5f, 90, UiTextAlignment.RIGHT)),
                Arrays.asList(
                    new MarketScreenerContentV1.RowV1(
                        "row-a",
                        Arrays.asList("深锚资源系统", "-0.35%"),
                        MarketScreenerContentV1.ToneV1.NEGATIVE),
                    new MarketScreenerContentV1.RowV1(
                        "row-b",
                        Arrays.asList("晶格材料集团", "+4.80%"),
                        MarketScreenerContentV1.ToneV1.POSITIVE)),
                "row-b",
                (row, index) -> {
                  return;
                })
            .pager(
                new MarketScreenerContentV1.PagerV1(
                    "页 1/2",
                    "<",
                    ">",
                    false,
                    true,
                    () -> {
                      return;
                    },
                    nextClicks::incrementAndGet))
            .build();
    MarketScreenerViewV1 view = new MarketScreenerViewV1(900, 600, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(900f, 600f), context);
    root.paint(context);

    assertEquals(0, view.tabs().selectedIndex());
    assertTrue(view.tabs().bounds().isPositive());
    assertEquals(2, view.toolbarButtons().size());
    assertNotNull(view.table());
    assertEquals(2, view.table().rows().size());
    assertEquals("row-b", view.table().selectedRowId());
    assertFalse(view.previousButton().isEnabled());
    assertTrue(view.nextButton().isEnabled());
    assertTrue(view.scrollView().viewportBounds().height() > 0f);
    assertFalse(context.fills().isEmpty());
    assertFalse(context.texts().isEmpty());
    assertEquals(context.pushedClips().size(), context.popCount());

    click(root, center(view.action("sort-change").bounds()));
    click(root, center(view.nextButton().bounds()));
    root.dispatchInput(UiInputEventV1.pointerDown(675f, 16f, 0));
    assertEquals(1, actionClicks.get());
    assertEquals(1, nextClicks.get());
    assertEquals(1, selectedTab.get());
  }

  @Test
  void heatmapTilesDoNotOverlapAndRespondToPointerAndKeyboard() {
    List<String> selectedSectors = new ArrayList<String>();
    List<MarketScreenerContentV1.HeatmapTileV1> tiles =
        Arrays.asList(
            tile("sector-a", "采矿 / 冶炼", "+0.70%", true),
            tile("sector-b", "农业", "+0.06%", false),
            tile("sector-c", "能源", "-0.60%", false),
            tile("sector-d", "物流与贸易", "-0.80%", false),
            tile("sector-e", "电子与科研", "+0.90%", false),
            tile("sector-f", "未分类", "待历史", false));
    List<MarketScreenerContentV1.RowV1> ranking = new ArrayList<MarketScreenerContentV1.RowV1>();
    for (MarketScreenerContentV1.HeatmapTileV1 tile : tiles) {
      ranking.add(
          new MarketScreenerContentV1.RowV1(
              "sector-row-" + tile.sectorId(),
              Arrays.asList(tile.name(), tile.returnText(), tile.breadthText(), tile.leaderText()),
              tile.tone()));
    }
    MarketScreenerContentV1 content =
        MarketScreenerContentV1.builder("列表", "板块热度")
            .selectedView(
                MarketScreenerContentV1.ViewV1.HEATMAP,
                index -> {
                  return;
                })
            .summary("82 家上市公司", "板块表现")
            .list(
                "板块排行",
                Arrays.asList(
                    new MarketScreenerContentV1.ColumnV1("行业", 0.3f, 100, UiTextAlignment.LEFT),
                    new MarketScreenerContentV1.ColumnV1("周期涨跌", 0.2f, 80, UiTextAlignment.RIGHT),
                    new MarketScreenerContentV1.ColumnV1(
                        "涨 / 跌 / 平", 0.2f, 100, UiTextAlignment.LEFT),
                    new MarketScreenerContentV1.ColumnV1("领涨公司", 0.3f, 120, UiTextAlignment.LEFT)),
                ranking,
                "sector-row-sector-a",
                (row, index) -> {
                  return;
                })
            .heatmap("板块热度", tiles, selectedSectors::add)
            .build();
    MarketScreenerViewV1 view = new MarketScreenerViewV1(1000, 560, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 560f), context);
    root.paint(context);

    SectorHeatmapV1 heatmap = view.heatmap();
    assertNotNull(heatmap);
    assertEquals(6, heatmap.tileCount());
    for (int index = 0; index < heatmap.tileCount(); index++) {
      assertTrue(heatmap.tileBounds(index).isPositive());
    }
    UiRect first = heatmap.tileBounds(0);
    UiRect second = heatmap.tileBounds(1);
    UiRect fifth = heatmap.tileBounds(4);
    assertTrue(first.right() <= second.x());
    assertTrue(first.bottom() <= fifth.y());

    click(root, center(heatmap.tileBounds(2)));
    assertEquals(Collections.singletonList("sector-c"), selectedSectors);

    root.requestFocus(heatmap);
    root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_RIGHT, 0));
    root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ENTER, 0));
    assertEquals(Arrays.asList("sector-c", "sector-d"), selectedSectors);
    assertEquals(context.pushedClips().size(), context.popCount());
  }

  @Test
  void focusedHeatmapKeepsOneRoundedTileOutlineWithoutRootRectangleOrDecorationStrips() {
    List<String> selectedSectors = new ArrayList<String>();
    MarketScreenerContentV1.HeatmapTileV1 selected =
        tile("sector-positive", "采矿 / 冶炼", "+0.70%", true);
    MarketScreenerContentV1.HeatmapTileV1 other = tile("sector-negative", "能源", "-0.60%", false);
    SectorHeatmapV1 heatmap =
        new SectorHeatmapV1(
            UiStyle.fixed(540, 112), Arrays.asList(selected, other), selectedSectors::add);
    UiRoot root = new UiRoot(heatmap);
    root.registerFocusTarget(heatmap);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(540f, 112f), context);
    root.requestFocus(heatmap);
    root.paint(context);

    assertEquals(2, context.roundedStrokes().size());
    assertTrue(context.strokes().isEmpty());
    for (String stroke : context.roundedStrokes()) {
      assertTrue(stroke.contains(":r=10.0:"));
    }
    assertEquals(4, context.roundedFills().size());
    assertEquals(context.roundedFills().size(), context.fillBounds().size());
    for (UiRect fill : context.fillBounds()) {
      assertTrue(fill.equals(heatmap.tileBounds(0)) || fill.equals(heatmap.tileBounds(1)));
    }
  }

  @Test
  void contentRejectsDuplicateActionsAndMalformedRows() {
    MarketScreenerContentV1.ActionV1 action =
        new MarketScreenerContentV1.ActionV1(
            "dup",
            "涨跌",
            true,
            false,
            () -> {
              return;
            });
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketScreenerContentV1.builder("列表", "板块热度")
                .selectedView(
                    MarketScreenerContentV1.ViewV1.LIST,
                    index -> {
                      return;
                    })
                .toolbar(Arrays.asList(action, action))
                .list(
                    "",
                    Collections.singletonList(
                        new MarketScreenerContentV1.ColumnV1("公司", 1f, 80, UiTextAlignment.LEFT)),
                    Collections.emptyList(),
                    "",
                    null)
                .build());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MarketScreenerContentV1.builder("列表", "板块热度")
                .selectedView(
                    MarketScreenerContentV1.ViewV1.LIST,
                    index -> {
                      return;
                    })
                .list(
                    "",
                    Collections.singletonList(
                        new MarketScreenerContentV1.ColumnV1("公司", 1f, 80, UiTextAlignment.LEFT)),
                    Collections.singletonList(
                        new MarketScreenerContentV1.RowV1(
                            "bad-row",
                            Arrays.asList("公司", "多余列"),
                            MarketScreenerContentV1.ToneV1.TEXT)),
                    "",
                    null)
                .build());
  }

  private static MarketScreenerContentV1.HeatmapTileV1 tile(
      String sectorId, String name, String returnText, boolean selected) {
    return new MarketScreenerContentV1.HeatmapTileV1(
        sectorId,
        name,
        returnText,
        "上涨 8   下跌 3   平盘 0",
        "领涨 示例公司 +1.20%",
        returnText.startsWith("-")
            ? MarketScreenerContentV1.ToneV1.NEGATIVE
            : returnText.startsWith("+")
                ? MarketScreenerContentV1.ToneV1.POSITIVE
                : MarketScreenerContentV1.ToneV1.MUTED,
        0.4f,
        selected);
  }

  private static void click(UiRoot root, float[] point) {
    root.dispatchInput(UiInputEventV1.pointerDown(point[0], point[1], 0));
    root.dispatchInput(UiInputEventV1.pointerUp(point[0], point[1], 0));
  }

  private static float[] center(UiRect bounds) {
    return new float[] {bounds.x() + bounds.width() * 0.5f, bounds.y() + bounds.height() * 0.5f};
  }
}
