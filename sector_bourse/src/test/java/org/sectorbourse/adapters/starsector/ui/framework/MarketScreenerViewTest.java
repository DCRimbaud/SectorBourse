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
import org.sectorbourse.ui.TradingWorkstationPortholeV1;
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
    assertFalse(
        view.portholeBounds().isPositive(), "list mode must not reserve a heatmap porthole");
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
    UiRect tabBounds = view.tabs().bounds();
    click(
        root,
        new float[] {
          tabBounds.x() + tabBounds.width() * 0.75f, tabBounds.y() + tabBounds.height() * 0.5f
        });
    assertEquals(1, actionClicks.get());
    assertEquals(1, nextClicks.get());
    assertEquals(1, selectedTab.get());
  }

  @Test
  void filterRailPairsShortActionsAndGivesLongLabelsAFullRow() {
    List<MarketScreenerContentV1.ActionV1> toolbar =
        Arrays.asList(
            new MarketScreenerContentV1.ActionV1("short-a", "Alpha", true, false, () -> {}),
            new MarketScreenerContentV1.ActionV1("short-b", "Beta", true, false, () -> {}),
            new MarketScreenerContentV1.ActionV1(
                "long-c", "Company ranking and filters", true, false, () -> {}),
            new MarketScreenerContentV1.ActionV1("short-d", "Gamma", true, false, () -> {}));
    MarketScreenerContentV1 content =
        MarketScreenerContentV1.builder("List", "Heatmap")
            .selectedView(MarketScreenerContentV1.ViewV1.HEATMAP, index -> {})
            .toolbar(toolbar)
            .heatmap(
                "Company heatmap",
                Arrays.asList(
                    weightedTile("company-a", "+1.00%", 2d),
                    weightedTile("company-b", "-1.00%", 1d)),
                id -> {})
            .heatmapFitsViewport(true)
            .build();
    MarketScreenerViewV1 view = new MarketScreenerViewV1(900, 560, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(900f, 560f), context);

    Button alpha = view.toolbarButtons().get(0);
    Button beta = view.toolbarButtons().get(1);
    Button longAction = view.toolbarButtons().get(2);
    Button gamma = view.toolbarButtons().get(3);
    assertTrue(view.tabs().bounds().right() <= view.scrollView().bounds().x());
    assertEquals(alpha.bounds().y(), beta.bounds().y(), 0.001f);
    assertTrue(beta.bounds().x() > alpha.bounds().x());
    assertTrue(longAction.bounds().y() > alpha.bounds().y());
    assertTrue(longAction.bounds().width() > alpha.bounds().width() * 1.5f);
    assertTrue(gamma.bounds().y() > longAction.bounds().y());
  }

  @Test
  void companyCardDragsInsideMainContentWithoutRebuildingHeatmap() {
    AtomicInteger enterTrade = new AtomicInteger();
    AtomicInteger watchlist = new AtomicInteger();
    AtomicInteger close = new AtomicInteger();
    AtomicInteger heatmapClicks = new AtomicInteger();
    float[] latestNormalized = new float[] {0.2f, 0.2f};
    MarketScreenerContentV1.CompanyCardV1 cardSpec =
        companyCard(
            "company-a",
            "+1.00%",
            MarketScreenerContentV1.ToneV1.POSITIVE,
            0.2f,
            0.2f,
            enterTrade::incrementAndGet,
            watchlist::incrementAndGet,
            close::incrementAndGet,
            (normalizedX, normalizedY) -> {
              latestNormalized[0] = normalizedX;
              latestNormalized[1] = normalizedY;
            });
    MarketScreenerContentV1 content =
        MarketScreenerContentV1.builder("列表", "热力图")
            .selectedView(MarketScreenerContentV1.ViewV1.HEATMAP, index -> {})
            .heatmap(
                "公司热力图",
                Arrays.asList(
                    weightedTile("company-a", "+1.00%", 3d),
                    weightedTile("company-b", "-1.00%", 1d)),
                id -> heatmapClicks.incrementAndGet())
            .heatmapFitsViewport(true)
            .companyCard(cardSpec)
            .build();
    MarketScreenerViewV1 view = new MarketScreenerViewV1(1000, 600, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 600f), context);
    root.paint(context);

    FloatingCompanyCardV1 card = view.companyCard();
    assertNotNull(card);
    assertEquals(5, card.detailRowCount());
    assertTrue(
        context.texts().stream().anyMatch(text -> text.contains("公司与持仓")),
        "company card must render the migrated company and position section title");
    assertTrue(
        context.texts().stream().anyMatch(text -> text.contains("当前市值")),
        "company card must render market cap from the removed market inspector");
    assertTrue(
        context.texts().stream().anyMatch(text -> text.contains("活动委托")),
        "company card must render active order count from the removed market inspector");
    assertTrue(card.bounds().isPositive());
    assertTrue(card.bounds().x() >= view.scrollView().bounds().x());
    assertTrue(card.bounds().bottom() <= view.scrollView().bounds().bottom() + 0.5f);
    SectorHeatmapV1 retainedHeatmap = view.heatmap();

    int visibleTile = -1;
    for (int index = 0; index < retainedHeatmap.tileCount(); index++) {
      float[] point = center(retainedHeatmap.tileBounds(index));
      if (!card.bounds().contains(point[0], point[1])) {
        visibleTile = index;
        break;
      }
    }
    assertTrue(visibleTile >= 0, "test fixture must leave one heatmap tile outside the card");
    click(root, center(retainedHeatmap.tileBounds(visibleTile)));
    assertEquals(1, heatmapClicks.get(), "clicks outside the card must reach the heatmap");

    UiRect initial = card.bounds();
    float startX = initial.x() + 22f;
    float startY = initial.y() + 20f;
    root.dispatchInput(UiInputEventV1.pointerDown(startX, startY, 0));
    root.dispatchInput(UiInputEventV1.pointerMove(startX + 70f, startY + 55f, 0, true));
    root.dispatchInput(UiInputEventV1.pointerUp(startX + 70f, startY + 55f, 0));
    root.layout(UiRect.viewport(1000f, 600f), context);

    assertSame(retainedHeatmap, view.heatmap());
    assertTrue(
        card.bounds().x() > initial.x() || card.bounds().y() > initial.y(),
        "dragging the header must move the card");
    assertTrue(card.bounds().x() >= view.scrollView().bounds().x());
    assertTrue(card.bounds().bottom() <= view.scrollView().bounds().bottom() + 0.5f);
    assertTrue(latestNormalized[0] >= 0f && latestNormalized[0] <= 1f);
    assertTrue(latestNormalized[1] >= 0f && latestNormalized[1] <= 1f);

    int beforeActions = heatmapClicks.get();
    click(root, center(card.enterTradeButton().bounds()));
    click(root, center(card.watchlistButton().bounds()));
    click(root, center(((Button) card.focusTargets().get(0)).bounds()));
    assertEquals(1, enterTrade.get());
    assertEquals(1, watchlist.get());
    assertEquals(1, close.get());
    assertEquals(
        beforeActions, heatmapClicks.get(), "card actions must not fall through to heatmap");
  }

  @Test
  void companyCardSnapshotUpdateRetainsPositionAndRepaintsDirectionalTone() {
    List<MarketScreenerContentV1.ColumnV1> columns =
        Collections.singletonList(
            new MarketScreenerContentV1.ColumnV1("公司", 1f, 120, UiTextAlignment.LEFT));
    MarketScreenerContentV1 initial =
        MarketScreenerContentV1.builder("列表", "热力图")
            .selectedView(MarketScreenerContentV1.ViewV1.HEATMAP, index -> {})
            .list(
                "公司排行",
                columns,
                Collections.singletonList(
                    new MarketScreenerContentV1.RowV1(
                        "company-a",
                        Collections.singletonList("示例公司"),
                        MarketScreenerContentV1.ToneV1.TEXT)),
                "",
                (row, index) -> {})
            .heatmap(
                "公司热力图",
                Collections.singletonList(weightedTile("company-a", "+1.00%", 1d)),
                id -> {})
            .heatmapFitsViewport(true)
            .companyCard(
                companyCard(
                    "company-a",
                    "+1.00%",
                    MarketScreenerContentV1.ToneV1.POSITIVE,
                    0.37f,
                    0.28f,
                    () -> {},
                    () -> {},
                    () -> {},
                    (x, y) -> {}))
            .build();
    MarketScreenerContentV1 updated =
        MarketScreenerContentV1.builder("列表", "热力图")
            .selectedView(MarketScreenerContentV1.ViewV1.HEATMAP, index -> {})
            .list(
                "公司排行",
                columns,
                Collections.singletonList(
                    new MarketScreenerContentV1.RowV1(
                        "company-a",
                        Collections.singletonList("示例公司"),
                        MarketScreenerContentV1.ToneV1.TEXT)),
                "",
                (row, index) -> {})
            .heatmap(
                "公司热力图",
                Collections.singletonList(weightedTile("company-a", "-9.99%", 1d)),
                id -> {})
            .heatmapFitsViewport(true)
            .companyCard(
                companyCard(
                    "company-a",
                    "-9.77%",
                    MarketScreenerContentV1.ToneV1.NEGATIVE,
                    0.37f,
                    0.28f,
                    () -> {},
                    () -> {},
                    () -> {},
                    (x, y) -> {}))
            .build();
    MarketScreenerViewV1 view = new MarketScreenerViewV1(1000, 600, initial);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext firstPaint =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 600f), firstPaint);
    FloatingCompanyCardV1 retainedCard = view.companyCard();
    UiRect retainedBounds = retainedCard.bounds();

    assertTrue(view.updateContent(updated));
    root.layout(UiRect.viewport(1000f, 600f), firstPaint);
    assertSame(retainedCard, view.companyCard());
    assertEquals(retainedBounds, retainedCard.bounds());

    UiFrameworkTestSupport.RecordingRenderContext repaint =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(repaint);
    int metricIndex = -1;
    for (int index = 0; index < repaint.texts().size(); index++) {
      if (repaint.texts().get(index).startsWith("-9.77%:")
          && within(repaint.textBounds().get(index), retainedCard.bounds())) {
        metricIndex = index;
        break;
      }
    }
    assertTrue(metricIndex >= 0, repaint.texts().toString());
    UiTheme.Colors colors = UiTheme.defaults().colors();
    int expectedColor = colors.readableText(colors.negative(), colors.surfaceAlternate());
    assertTrue(
        repaint.texts().get(metricIndex).contains(":" + Integer.toHexString(expectedColor) + ":"),
        repaint.texts().get(metricIndex));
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
            .heatmapFitsViewport(true)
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
            .heatmapFitsViewport(true)
            .build();

    MarketScreenerViewV1 view = new MarketScreenerViewV1(1000, 600, initial);
    SectorHeatmapV1 retainedHeatmap = view.heatmap();
    ScrollView retainedScroll = view.scrollView();

    assertTrue(view.updateContent(updated));
    assertSame(retainedHeatmap, view.heatmap());
    assertSame(retainedScroll, view.scrollView());
    assertEquals("+9.99%", view.heatmap().tiles().get(0).returnText());
    assertTrue(view.action("sort-cap").isSelected());

    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 600f), context);
    root.paint(context);
    assertFalse(
        context.texts().stream().anyMatch(text -> text.contains("新摘要") || text.contains("公司热力图")),
        context.texts().toString());
    assertTrue(context.texts().stream().anyMatch(text -> text.contains("+9.99%")));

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

  /**
   * 列表模式原地刷新必须复用同一张真实表格。
   *
   * <p>热力图模式不再创建隐藏排行表后，列表模式仍是唯一挂载 Table 的路径；这里保护区切换、 选中行和行数据刷新不会误删该节点，避免回归成整棵树每 tick 重建。
   */
  @Test
  void listSnapshotUpdateReusesRetainedTableAndSelectedRow() {
    List<MarketScreenerContentV1.ColumnV1> columns =
        Arrays.asList(
            new MarketScreenerContentV1.ColumnV1("公司", 0.6f, 120, UiTextAlignment.LEFT),
            new MarketScreenerContentV1.ColumnV1("涨跌", 0.4f, 80, UiTextAlignment.RIGHT));
    MarketScreenerContentV1 first =
        MarketScreenerContentV1.builder("列表", "板块热度")
            .selectedView(MarketScreenerContentV1.ViewV1.LIST, index -> {})
            .list(
                "行情列表",
                columns,
                Arrays.asList(
                    new MarketScreenerContentV1.RowV1(
                        "row-a",
                        Arrays.asList("深锚资源", "+1.00%"),
                        MarketScreenerContentV1.ToneV1.POSITIVE),
                    new MarketScreenerContentV1.RowV1(
                        "row-b",
                        Arrays.asList("晶格材料", "-1.00%"),
                        MarketScreenerContentV1.ToneV1.NEGATIVE)),
                "row-b",
                (row, index) -> {})
            .build();
    MarketScreenerContentV1 second =
        MarketScreenerContentV1.builder("列表", "板块热度")
            .selectedView(MarketScreenerContentV1.ViewV1.LIST, index -> {})
            .list(
                "行情列表",
                columns,
                Arrays.asList(
                    new MarketScreenerContentV1.RowV1(
                        "row-a",
                        Arrays.asList("深锚资源", "+9.99%"),
                        MarketScreenerContentV1.ToneV1.POSITIVE),
                    new MarketScreenerContentV1.RowV1(
                        "row-b",
                        Arrays.asList("晶格材料", "-2.00%"),
                        MarketScreenerContentV1.ToneV1.NEGATIVE)),
                "row-a",
                (row, index) -> {})
            .build();
    MarketScreenerViewV1 view = new MarketScreenerViewV1(900, 520, first);
    Table table = view.table();
    assertNotNull(table);

    assertTrue(view.updateContent(second));
    assertSame(table, view.table());
    assertEquals("row-a", view.table().selectedRowId());
    assertEquals("row-b", view.table().rows().get(1).rowId());
  }

  @Test
  void marketBreadthUpdateReusesSummaryTreeWithoutChangingStructure() {
    List<MarketScreenerContentV1.ColumnV1> columns =
        Collections.singletonList(
            new MarketScreenerContentV1.ColumnV1("公司", 1f, 120, UiTextAlignment.LEFT));
    MarketScreenerContentV1 first =
        MarketScreenerContentV1.builder("列表", "热力图")
            .selectedView(MarketScreenerContentV1.ViewV1.LIST, index -> {})
            .summary("3 家公司", "板块表现")
            .breadth(2, 1, 0)
            .list(
                "行情列表",
                columns,
                Collections.singletonList(
                    new MarketScreenerContentV1.RowV1(
                        "row-a",
                        Collections.singletonList("深锚资源"),
                        MarketScreenerContentV1.ToneV1.TEXT)),
                "",
                (row, index) -> {})
            .build();
    MarketScreenerContentV1 second =
        MarketScreenerContentV1.builder("列表", "热力图")
            .selectedView(MarketScreenerContentV1.ViewV1.LIST, index -> {})
            .summary("3 家公司", "板块表现")
            .breadth(1, 2, 0)
            .list(
                "行情列表",
                columns,
                Collections.singletonList(
                    new MarketScreenerContentV1.RowV1(
                        "row-a",
                        Collections.singletonList("深锚资源"),
                        MarketScreenerContentV1.ToneV1.TEXT)),
                "",
                (row, index) -> {})
            .build();
    MarketScreenerViewV1 view = new MarketScreenerViewV1(900, 520, first);
    ScrollView retainedScroll = view.scrollView();
    assertTrue(view.updateContent(second));
    assertSame(retainedScroll, view.scrollView());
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
  void industryHeatmapFillsSquareAndLeavesRightStripForPorthole() {
    List<MarketScreenerContentV1.HeatmapTileV1> tiles =
        Arrays.asList(
            tile("sector-a", "采矿", "+0.70%", true),
            tile("sector-b", "农业", "+0.06%", false),
            tile("sector-c", "能源", "-0.60%", false),
            tile("sector-d", "物流", "-0.80%", false),
            tile("sector-e", "科研", "+0.90%", false),
            tile("sector-f", "服务", "-0.20%", false));
    MarketScreenerContentV1 content =
        MarketScreenerContentV1.builder("列表", "板块热度")
            .selectedView(MarketScreenerContentV1.ViewV1.HEATMAP, index -> {})
            .summary("82 家上市公司", "观察周期 周涨跌")
            .heatmap("行业热力图", tiles, sectorId -> {})
            .build();
    MarketScreenerViewV1 view = new MarketScreenerViewV1(1400, 760, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1400f, 760f), context);
    root.paint(context);

    ScrollView scroll = view.scrollView();
    SectorHeatmapV1 heatmap = view.heatmap();
    UiRect hole = view.portholeBounds();
    assertNotNull(heatmap);
    assertEquals(
        heatmap.bounds().width(),
        heatmap.bounds().height(),
        0.01f,
        "industry heatmap must fill a true square instead of a wide shallow strip");
    assertEquals(
        scroll.bounds().width(),
        scroll.bounds().height(),
        0.01f,
        "the fixed heatmap viewport itself must remain square");
    assertTrue(
        hole.isPositive(),
        "industry heatmap must expose the remaining right-side observation window");
    assertEquals(
        scroll.bounds().right() + TradingWorkstationPortholeV1.CONTENT_GAP,
        hole.x(),
        0.01f,
        "porthole left edge must follow the square with the shared content gap");
    assertEquals(
        1400f - 6f - TradingWorkstationPortholeV1.SIDE_MARGIN,
        hole.right(),
        0.01f,
        "porthole must consume the full safe remainder to the right");
    assertEquals(
        760f - 6f - TradingWorkstationPortholeV1.BOTTOM_MARGIN,
        hole.bottom(),
        0.01f,
        "porthole must consume the full safe height beside the square");
    assertEquals(6f + TradingWorkstationPortholeV1.CONTENT_GAP, hole.y(), 0.01f);
    for (int index = 0; index < heatmap.tileCount(); index++) {
      assertFalse(
          overlaps(heatmap.tileBounds(index), hole),
          "porthole must never cover an industry heatmap tile");
    }
    assertEquals(
        4,
        context.chamferedRoundedHoleFills().size(),
        "the page-level market armor must cut all four solid bands around the right-side "
            + "porthole; the square heatmap panel does not overlap the hole and stays intact");
    assertEquals(
        view.bounds(),
        context.chamferedFillBounds().get(0),
        "market page armor must use the host panel outer bounds exactly once instead of "
            + "insetting a second card-level panel inside it");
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
  void hundredPlusCompaniesFillFixedViewportWithoutOverlap() {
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
    MarketScreenerContentV1 content =
        MarketScreenerContentV1.builder("列表", "热力图")
            .selectedView(MarketScreenerContentV1.ViewV1.HEATMAP, index -> {})
            .summary("120 家公司", "摘要与标题不应占用热力图视口")
            .heatmap("公司热力图", tiles, MarketScreenerViewTest::rejectUnexpectedHeatmapSelection)
            .heatmapFitsViewport(true)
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
    ScrollView scroll = view.scrollView();
    assertNotNull(heatmap);
    assertEquals(120, heatmap.tileCount());
    assertEquals(
        Math.round(scroll.viewportBounds().height()),
        scroll.contentHeight(),
        "fixed company heatmap must not grow the outer scroll content");
    assertEquals(0, scroll.scrollY());
    assertFalse(
        context.texts().stream()
            .anyMatch(
                text ->
                    text.contains("120 家公司") || text.contains("公司热力图") || text.contains("摘要与标题")),
        context.texts().toString());
    UiRect heatmapBounds = heatmap.bounds();
    UiRect viewport = scroll.contentViewport();
    assertTrue(heatmapBounds.bottom() <= viewport.bottom() + 0.5f);
    for (int index = 0; index < heatmap.tileCount(); index++) {
      UiRect tileBounds = heatmap.tileBounds(index);
      assertTrue(tileBounds.isPositive());
      assertTrue(within(tileBounds, heatmapBounds), "tile escaped fixed heatmap viewport");
      for (int other = index + 1; other < heatmap.tileCount(); other++) {
        assertFalse(overlaps(heatmap.tileBounds(index), heatmap.tileBounds(other)));
      }
    }
    assertTrue(area(heatmap.tileBounds(0)) > area(heatmap.tileBounds(119)));
  }

  /**
   * 几百家公司必须全部压在固定视口内，且最后一块仍可直接命中。
   *
   * <p>公司数量增加时不能再把正文撑成多倍高度的长列表；这里同时验证 ScrollView 不产生滚动、 最小权重公司仍有正面积，并且鼠标不需要先滚到底就能选中。
   */
  @Test
  void hundredsOfCompanyTilesFitInsideFixedViewportAndRemainClickable() {
    List<MarketScreenerContentV1.HeatmapTileV1> tiles =
        new ArrayList<MarketScreenerContentV1.HeatmapTileV1>();
    for (int index = 0; index < 320; index++) {
      tiles.add(
          weightedTile(
              "company-" + index,
              (index % 2 == 0 ? "+" : "-")
                  + String.format(java.util.Locale.ROOT, "%.2f%%", (index + 1) * 0.02d),
              320d - index * 0.5d));
    }
    List<String> selected = new ArrayList<String>();
    MarketScreenerContentV1 content =
        MarketScreenerContentV1.builder("列表", "热力图")
            .selectedView(MarketScreenerContentV1.ViewV1.HEATMAP, index -> {})
            .summary("320 家公司", "按市值权重显示全部公司")
            .heatmap("公司热力图", tiles, selected::add)
            .heatmapFitsViewport(true)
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
    assertEquals(320, heatmap.tileCount());
    ScrollView scroll = view.scrollView();
    assertFalse(view.portholeBounds().isPositive());
    assertEquals(0, scroll.scrollY(), "fixed company heatmap must not need outer scrolling");
    assertTrue(
        scroll.contentHeight() <= Math.round(scroll.viewportBounds().height()),
        "320 companies must fit inside the red viewport");
    UiRect viewport = scroll.contentViewport();
    for (int index = 0; index < heatmap.tileCount(); index++) {
      UiRect tile = heatmap.tileBounds(index);
      assertTrue(tile.isPositive(), "fixed viewport must not drop a company tile");
      assertTrue(within(tile, heatmap.bounds()), "company tile escaped heatmap bounds");
      assertTrue(
          tile.y() >= viewport.y() - 0.5f && tile.bottom() <= viewport.bottom() + 0.5f,
          "company tile escaped the visible heatmap viewport");
    }

    click(root, center(heatmap.tileBounds(319)));
    assertEquals(Collections.singletonList("company-319"), selected);
  }

  @Test
  void keyboardNavigationKeepsFocusedTileInsideFixedViewport() {
    List<MarketScreenerContentV1.HeatmapTileV1> tiles =
        new ArrayList<MarketScreenerContentV1.HeatmapTileV1>();
    for (int index = 0; index < 160; index++) {
      tiles.add(weightedTile("keyboard-company-" + index, "+1.00%", 160d - index * 0.5d));
    }
    List<String> selected = new ArrayList<String>();
    MarketScreenerContentV1 content =
        MarketScreenerContentV1.builder("列表", "热力图")
            .selectedView(MarketScreenerContentV1.ViewV1.HEATMAP, index -> {})
            .summary("160 家公司", "方向键聚焦的色块必须滚入可见视口")
            .heatmap("公司热力图", tiles, selected::add)
            .heatmapFitsViewport(true)
            .build();
    MarketScreenerViewV1 view = new MarketScreenerViewV1(1000, 560, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    SectorHeatmapV1 heatmap = view.heatmap();
    assertNotNull(heatmap);
    root.registerFocusTarget(heatmap);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 560f), context);
    root.requestFocus(heatmap);
    root.paint(context);

    for (int step = 0; step < 80; step++) {
      assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_DOWN, 0)));
    }
    ScrollView scroll = view.scrollView();
    assertEquals(0, scroll.scrollY(), "all focused tiles already fit the fixed viewport");
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ENTER, 0)));
    assertEquals(1, selected.size());

    int focusedIndex = -1;
    for (int index = 0; index < heatmap.tileCount(); index++) {
      if (heatmap.tiles().get(index).sectorId().equals(selected.get(0))) {
        focusedIndex = index;
        break;
      }
    }
    assertTrue(focusedIndex >= 0);
    UiRect focused = heatmap.tileBounds(focusedIndex);
    UiRect viewport = scroll.contentViewport();
    assertTrue(within(focused, heatmap.bounds()), "focused tile must remain inside heatmap");
    assertTrue(focused.y() >= viewport.y() - 0.5f, "focused tile must not remain above viewport");
    assertTrue(
        focused.bottom() <= viewport.bottom() + 0.5f,
        "focused tile must not remain below viewport");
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
  void heatmapReusesWrappedTextLayoutAcrossHoverAndScrollRepaints() {
    MarketScreenerContentV1.HeatmapTileV1 tile =
        new MarketScreenerContentV1.HeatmapTileV1(
            "company-cached",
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
    UiFrameworkTestSupport.RecordingRenderContext first =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(150f, 120f), first);
    root.paint(first);
    assertTrue(first.textWidthCalls() > 0, "first paint must measure wrapped heatmap text");

    // 悬停会触发局部重绘，但文字、主题和块尺寸都未变化，排版缓存不得再次执行 textWidth/拆词。
    root.dispatchInput(UiInputEventV1.pointerMove(20f, 20f, 0, false));
    UiFrameworkTestSupport.RecordingRenderContext hovered =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(hovered);
    assertEquals(
        0, hovered.textWidthCalls(), "hover repaint must reuse cached heatmap text layout");

    // 外层滚动只累计偏移并平移绘制矩形；内容宽高不变时仍应命中同一份相对排版缓存。
    heatmap.translateTree(0f, -18f);
    UiFrameworkTestSupport.RecordingRenderContext scrolled =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(scrolled);
    assertEquals(
        0, scrolled.textWidthCalls(), "scroll repaint must reuse cached heatmap text layout");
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

  @Test
  void heatmapToneNormalizesNonDirectionalSemanticColorsWithoutOpeningTileValidation() {
    assertEquals(
        MarketScreenerContentV1.ToneV1.MUTED,
        MarketScreenerContentV1.heatmapTone(MarketScreenerContentV1.ToneV1.TEXT));
    for (MarketScreenerContentV1.ToneV1 tone : MarketScreenerContentV1.ToneV1.values()) {
      MarketScreenerContentV1.ToneV1 expected =
          tone == MarketScreenerContentV1.ToneV1.POSITIVE
                  || tone == MarketScreenerContentV1.ToneV1.NEGATIVE
              ? tone
              : MarketScreenerContentV1.ToneV1.MUTED;
      assertEquals(expected, MarketScreenerContentV1.heatmapTone(tone));
    }
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new MarketScreenerContentV1.HeatmapTileV1(
                "zero", "零涨跌", "0.00%", "", "", MarketScreenerContentV1.ToneV1.TEXT, 0.2f, false));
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

  private static MarketScreenerContentV1.CompanyCardV1 companyCard(
      String instrumentId,
      String periodValue,
      MarketScreenerContentV1.ToneV1 periodTone,
      float normalizedX,
      float normalizedY,
      Runnable enterTrade,
      Runnable watchlist,
      Runnable close,
      MarketScreenerContentV1.CardPositionListenerV1 positionListener) {
    return new MarketScreenerContentV1.CompanyCardV1(
        instrumentId,
        "示例公司",
        UiTheme.defaults().colors().text(),
        "采矿 · SXB",
        Arrays.asList(
            new MarketScreenerContentV1.CardMetricV1(
                "最新价", "12.34", MarketScreenerContentV1.ToneV1.TEXT),
            new MarketScreenerContentV1.CardMetricV1("周期涨跌", periodValue, periodTone),
            new MarketScreenerContentV1.CardMetricV1(
                "资产规模", "8.20B", MarketScreenerContentV1.ToneV1.TEXT),
            new MarketScreenerContentV1.CardMetricV1(
                "状态", "正常交易", MarketScreenerContentV1.ToneV1.MUTED)),
        "公司与持仓",
        Arrays.asList(
            new MarketScreenerContentV1.CardMetricV1(
                "当前市值", "9.15M cr", MarketScreenerContentV1.ToneV1.TEXT),
            new MarketScreenerContentV1.CardMetricV1(
                "覆盖市场", "6", MarketScreenerContentV1.ToneV1.TEXT),
            new MarketScreenerContentV1.CardMetricV1(
                "最近更新", "206-03-05", MarketScreenerContentV1.ToneV1.MUTED),
            new MarketScreenerContentV1.CardMetricV1(
                "当前持仓", "0", MarketScreenerContentV1.ToneV1.TEXT),
            new MarketScreenerContentV1.CardMetricV1(
                "活动委托", "0", MarketScreenerContentV1.ToneV1.TEXT)),
        "进入交易",
        enterTrade,
        "加入自选",
        false,
        watchlist,
        "关闭",
        close,
        normalizedX,
        normalizedY,
        positionListener);
  }

  private static boolean overlaps(UiRect first, UiRect second) {
    return first.x() < second.right()
        && first.right() > second.x()
        && first.y() < second.bottom()
        && first.bottom() > second.y();
  }

  private static boolean within(UiRect inner, UiRect outer) {
    return inner.x() >= outer.x() - 0.5f
        && inner.y() >= outer.y() - 0.5f
        && inner.right() <= outer.right() + 0.5f
        && inner.bottom() <= outer.bottom() + 0.5f;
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
