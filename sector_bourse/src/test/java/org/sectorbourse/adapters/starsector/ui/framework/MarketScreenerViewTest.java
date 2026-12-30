/*
 * 测试职责：验证行情页共享列表/板块热度视图的测量、动作、分页、tile 命中和键盘切换。
 * 失败诊断：先检查内容规格构造校验，再检查 retained bounds、hitTest 与回调次数。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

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
  void sameStructureSnapshotUpdateReusesRetainedNodesAndRefreshesData() {
    List<MarketScreenerContentV1.ColumnV1> columns =
        Arrays.asList(
            new MarketScreenerContentV1.ColumnV1("公司", 0.5f, 120, UiTextAlignment.LEFT),
            new MarketScreenerContentV1.ColumnV1("周期涨跌", 0.5f, 90, UiTextAlignment.RIGHT));
    List<MarketScreenerContentV1.ActionV1> firstToolbar =
        Arrays.asList(
            new MarketScreenerContentV1.ActionV1(
                "sort-change",
                "涨跌",
                true,
                true,
                () -> {
                  return;
                }),
            new MarketScreenerContentV1.ActionV1(
                "sort-cap",
                "市值",
                true,
                false,
                () -> {
                  return;
                }));
    List<MarketScreenerContentV1.ActionV1> nextToolbar =
        Arrays.asList(
            new MarketScreenerContentV1.ActionV1(
                "sort-change",
                "涨跌",
                true,
                false,
                () -> {
                  return;
                }),
            new MarketScreenerContentV1.ActionV1(
                "sort-cap",
                "市值",
                true,
                true,
                () -> {
                  return;
                }));
    MarketScreenerContentV1 initial =
        MarketScreenerContentV1.builder("列表", "板块热度")
            .selectedView(
                MarketScreenerContentV1.ViewV1.HEATMAP,
                index -> {
                  return;
                })
            .toolbar(firstToolbar)
            .summary("82 家上市公司", "旧摘要")
            .list(
                "公司排行",
                columns,
                Arrays.asList(
                    new MarketScreenerContentV1.RowV1(
                        "row-a",
                        Arrays.asList("旧公司", "+1.00%"),
                        MarketScreenerContentV1.ToneV1.POSITIVE),
                    new MarketScreenerContentV1.RowV1(
                        "row-b",
                        Arrays.asList("旧公司二", "-1.00%"),
                        MarketScreenerContentV1.ToneV1.NEGATIVE)),
                "row-b",
                (row, index) -> {
                  return;
                })
            .heatmap(
                "公司热力图",
                Arrays.asList(
                    weightedTile("company-a", "+1.00%", 2d),
                    weightedTile("company-b", "-1.00%", 1d)),
                sectorId -> {
                  return;
                })
            .build();
    MarketScreenerContentV1 updated =
        MarketScreenerContentV1.builder("列表", "板块热度")
            .selectedView(
                MarketScreenerContentV1.ViewV1.HEATMAP,
                index -> {
                  return;
                })
            .toolbar(nextToolbar)
            .summary("83 家上市公司", "新摘要")
            .list(
                "公司排行",
                columns,
                Arrays.asList(
                    new MarketScreenerContentV1.RowV1(
                        "row-a",
                        Arrays.asList("新公司", "+9.99%"),
                        MarketScreenerContentV1.ToneV1.POSITIVE),
                    new MarketScreenerContentV1.RowV1(
                        "row-c",
                        Arrays.asList("新公司二", "-2.00%"),
                        MarketScreenerContentV1.ToneV1.NEGATIVE)),
                "row-c",
                (row, index) -> {
                  return;
                })
            .heatmap(
                "公司热力图",
                Arrays.asList(
                    weightedTile("company-a", "+9.99%", 3d),
                    weightedTile("company-b", "-2.00%", 1d)),
                sectorId -> {
                  return;
                })
            .build();

    MarketScreenerViewV1 view = new MarketScreenerViewV1(1000, 600, initial);
    Table retainedTable = view.table();
    SectorHeatmapV1 retainedHeatmap = view.heatmap();
    ScrollView retainedScroll = view.scrollView();

    assertTrue(view.updateContent(updated));
    assertSame(retainedTable, view.table());
    assertSame(retainedHeatmap, view.heatmap());
    assertSame(retainedScroll, view.scrollView());
    assertEquals("row-c", view.table().selectedRowId());
    assertEquals("row-c", view.table().rows().get(1).rowId());
    assertEquals("+9.99%", view.heatmap().tiles().get(0).returnText());
    assertTrue(view.action("sort-cap").isSelected());

    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 600f), context);
    root.paint(context);
    assertTrue(
        context.texts().stream().anyMatch(text -> text.contains("新摘要")),
        context.texts().toString());
    assertTrue(
        context.texts().stream().anyMatch(text -> text.contains("新公司")),
        context.texts().toString());

    MarketScreenerContentV1 structuralChange =
        MarketScreenerContentV1.builder("列表", "板块热度")
            .selectedView(
                MarketScreenerContentV1.ViewV1.LIST,
                index -> {
                  return;
                })
            .toolbar(nextToolbar)
            .summary("83 家上市公司", "新摘要")
            .list(
                "公司排行",
                columns,
                Collections.singletonList(
                    new MarketScreenerContentV1.RowV1(
                        "row-a",
                        Arrays.asList("新公司", "+9.99%"),
                        MarketScreenerContentV1.ToneV1.POSITIVE)),
                "row-a",
                (row, index) -> {
                  return;
                })
            .build();
    assertFalse(view.updateContent(structuralChange));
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
    for (int left = 0; left < heatmap.tileCount(); left++) {
      UiRect first = heatmap.tileBounds(left);
      for (int right = left + 1; right < heatmap.tileCount(); right++) {
        assertFalse(overlaps(first, heatmap.tileBounds(right)));
      }
    }

    click(root, center(heatmap.tileBounds(2)));
    assertEquals(Collections.singletonList("sector-c"), selectedSectors);

    root.requestFocus(heatmap);
    root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_RIGHT, 0));
    root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ENTER, 0));
    assertEquals("sector-c", selectedSectors.get(0));
    assertEquals(2, selectedSectors.size());
    assertTrue(selectedSectors.get(1).startsWith("sector-"));
    assertFalse("sector-c".equals(selectedSectors.get(1)));
    assertEquals(context.pushedClips().size(), context.popCount());
  }

  @Test
  void treemapAreaFollowsMarketWeightAndKeepsSmallTileVisible() {
    List<MarketScreenerContentV1.HeatmapTileV1> tiles =
        Arrays.asList(
            weightedTile("large", "+1.00%", 8d),
            weightedTile("medium", "+0.50%", 2d),
            weightedTile("small", "-0.20%", 1d));
    SectorHeatmapV1 heatmap =
        new SectorHeatmapV1(
            UiStyle.fixed(900, 360),
            tiles,
            MarketScreenerViewTest::rejectUnexpectedHeatmapSelection);
    UiRoot root = new UiRoot(heatmap);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(900f, 360f), context);
    root.paint(context);

    UiRect large = heatmap.tileBounds(0);
    UiRect medium = heatmap.tileBounds(1);
    UiRect small = heatmap.tileBounds(2);
    assertTrue(large.isPositive());
    assertTrue(medium.isPositive());
    assertTrue(small.isPositive());
    assertTrue(area(large) > area(medium));
    assertTrue(area(medium) > area(small));
    assertFalse(overlaps(large, medium));
    assertFalse(overlaps(large, small));
    assertFalse(overlaps(medium, small));
  }

  @Test
  void unchangedWeightContentRefreshReusesTreemapGeometryUntilWeightChanges() {
    SectorHeatmapV1 heatmap =
        new SectorHeatmapV1(
            UiStyle.fixed(900, 360),
            Arrays.asList(
                weightedTile("large", "+1.00%", 8d),
                weightedTile("medium", "+0.50%", 2d),
                weightedTile("small", "-0.20%", 1d)),
            MarketScreenerViewTest::rejectUnexpectedHeatmapSelection);
    UiRoot root = new UiRoot(heatmap);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(900f, 360f), context);
    UiRect originalLarge = heatmap.tileBounds(0);

    heatmap.updateTiles(
        Arrays.asList(
            weightedTile("large", "-3.25%", 8d),
            weightedTile("medium", "+4.50%", 2d),
            weightedTile("small", "+0.10%", 1d)));
    root.layout(UiRect.viewport(900f, 360f), context);
    assertSame(originalLarge, heatmap.tileBounds(0), "同月同权重仅刷新涨跌色和文字时不得重新执行树图几何布局");
    assertEquals("-3.25%", heatmap.tiles().get(0).returnText());

    heatmap.updateTiles(
        Arrays.asList(
            weightedTile("large", "-3.25%", 12d),
            weightedTile("medium", "+4.50%", 2d),
            weightedTile("small", "+0.10%", 1d)));
    root.layout(UiRect.viewport(900f, 360f), context);
    assertNotSame(originalLarge, heatmap.tileBounds(0), "跨月权重改变后必须重新计算树图矩形");
  }

  @Test
  void hundredPlusCompaniesRemainOneScrollableTreemapWithoutOverlap() {
    List<MarketScreenerContentV1.HeatmapTileV1> tiles =
        new ArrayList<MarketScreenerContentV1.HeatmapTileV1>();
    for (int index = 0; index < 120; index++) {
      double weight = 120d - index;
      tiles.add(
          weightedTile(
              "company-" + index,
              (index % 2 == 0 ? "+" : "-")
                  + String.format(java.util.Locale.ROOT, "%.2f%%", (index + 1) * 0.05d),
              weight));
    }
    SectorHeatmapV1 heatmap =
        new SectorHeatmapV1(
            UiStyle.of().fillWidth(true),
            tiles,
            MarketScreenerViewTest::rejectUnexpectedHeatmapSelection);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    MeasureResult measured =
        heatmap.measure(MeasureSpec.exactly(1100), MeasureSpec.unspecified(), context);
    assertTrue(measured.height() > 2800, "120 companies must increase scroll content height");

    UiRoot root = new UiRoot(heatmap);
    root.layout(UiRect.viewport(1100f, measured.height()), context);
    root.paint(context);
    assertEquals(120, heatmap.tileCount());
    for (int index = 0; index < heatmap.tileCount(); index++) {
      assertTrue(heatmap.tileBounds(index).isPositive());
      for (int other = index + 1; other < heatmap.tileCount(); other++) {
        assertFalse(overlaps(heatmap.tileBounds(index), heatmap.tileBounds(other)));
      }
    }
    assertTrue(area(heatmap.tileBounds(0)) > area(heatmap.tileBounds(119)));
  }

  @Test
  void heatmapWrapsCompleteEnglishNameInsteadOfEllipsis() {
    MarketScreenerContentV1.HeatmapTileV1 tile =
        new MarketScreenerContentV1.HeatmapTileV1(
            "company-long",
            "Research Services",
            "+1.20%",
            "",
            "",
            MarketScreenerContentV1.ToneV1.POSITIVE,
            0.2f,
            false,
            "",
            0,
            4d);
    SectorHeatmapV1 heatmap =
        new SectorHeatmapV1(
            UiStyle.fixed(150, 120),
            Collections.singletonList(tile),
            MarketScreenerViewTest::rejectUnexpectedHeatmapSelection);
    UiRoot root = new UiRoot(heatmap);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(150f, 120f), context);
    root.paint(context);
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("Research")));
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("Services")));
    assertFalse(context.texts().stream().anyMatch(value -> value.contains("...")));
  }

  @Test
  void directionalSurfaceColorsFollowLunaLibConventionInsteadOfLocale() {
    try {
      UiTheme.activateDirectionConvention(PriceDirectionColorConvention.CHINESE, "en-US");
      UiTheme.Colors chinese = UiTheme.defaults().colors();
      int chineseUp = chinese.directionalFill(UiSemanticToneV1.POSITIVE, 0.5f, false);
      int chineseDown = chinese.directionalFill(UiSemanticToneV1.NEGATIVE, 0.5f, false);
      assertTrue(
          red(chineseUp) > green(chineseUp), "Chinese override must stay red-up even in en-US");
      assertTrue(
          green(chineseDown) > red(chineseDown),
          "Chinese override must stay green-down even in en-US");

      UiTheme.activateDirectionConvention(PriceDirectionColorConvention.INTERNATIONAL, "zh-CN");
      UiTheme.Colors international = UiTheme.defaults().colors();
      int internationalUp = international.directionalFill(UiSemanticToneV1.POSITIVE, 0.5f, false);
      int internationalDown = international.directionalFill(UiSemanticToneV1.NEGATIVE, 0.5f, false);
      assertTrue(
          green(internationalUp) > red(internationalUp),
          "International override must stay green-up");
      assertTrue(
          red(internationalDown) > green(internationalDown),
          "International override must stay red-down");
      assertTrue(contrast(internationalUp, international.directionalInk(internationalUp)) >= 4.5d);
      assertTrue(
          contrast(internationalDown, international.directionalInk(internationalDown)) >= 4.5d);
    } finally {
      UiTheme.resetActiveDirectionConvention();
    }
  }

  @Test
  void focusedHeatmapKeepsOneFlatDirectionalFillAndDarkOutlinePerTile() {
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

    assertTrue(context.roundedStrokes().isEmpty());
    assertEquals(2, context.strokes().size());
    // 热力图采用直角色块；实心填充是唯一热力编码，不再叠加圆角或第二条色杠。
    assertTrue(context.roundedFills().isEmpty());
    assertEquals(2, context.fillBounds().size());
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

  /** 纯布局测试不触发热力图选中路由；若几何或命中区域回归导致误触，立即以区块 ID 暴露失败现场。 */
  private static void rejectUnexpectedHeatmapSelection(String sectorId) {
    throw new AssertionError("unexpected heatmap selection: " + sectorId);
  }

  private static MarketScreenerContentV1.HeatmapTileV1 weightedTile(
      String id, String returnText, double weight) {
    return new MarketScreenerContentV1.HeatmapTileV1(
        id,
        id,
        returnText,
        "",
        "",
        returnText.startsWith("-")
            ? MarketScreenerContentV1.ToneV1.NEGATIVE
            : MarketScreenerContentV1.ToneV1.POSITIVE,
        0.5f,
        false,
        "",
        0,
        weight);
  }

  private static boolean overlaps(UiRect first, UiRect second) {
    return first.x() < second.right()
        && first.right() > second.x()
        && first.y() < second.bottom()
        && first.bottom() > second.y();
  }

  private static int red(int argb) {
    return (argb >>> 16) & 0xff;
  }

  private static int green(int argb) {
    return (argb >>> 8) & 0xff;
  }

  private static double contrast(int first, int second) {
    double light = luminance(first);
    double dark = luminance(second);
    if (light < dark) {
      double swap = light;
      light = dark;
      dark = swap;
    }
    return (light + 0.05d) / (dark + 0.05d);
  }

  private static double luminance(int argb) {
    return 0.2126d * linearChannel((argb >>> 16) & 0xff)
        + 0.7152d * linearChannel((argb >>> 8) & 0xff)
        + 0.0722d * linearChannel(argb & 0xff);
  }

  private static double linearChannel(int channel) {
    double normalized = channel / 255d;
    return normalized <= 0.03928d
        ? normalized / 12.92d
        : Math.pow((normalized + 0.055d) / 1.055d, 2.4d);
  }

  private static float area(UiRect rect) {
    return rect.width() * rect.height();
  }

  private static void click(UiRoot root, float[] point) {
    root.dispatchInput(UiInputEventV1.pointerDown(point[0], point[1], 0));
    root.dispatchInput(UiInputEventV1.pointerUp(point[0], point[1], 0));
  }

  private static float[] center(UiRect bounds) {
    return new float[] {bounds.x() + bounds.width() * 0.5f, bounds.y() + bounds.height() * 0.5f};
  }
}
