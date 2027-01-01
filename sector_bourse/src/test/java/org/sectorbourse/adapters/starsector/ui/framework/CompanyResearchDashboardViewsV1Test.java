/*
 * 测试职责：验证公司页新仪表盘、分栏视图、新闻筛选列表、详情弹窗和右侧检查器的真实 retained 行为。
 * 边界：只使用确定性内容与记录绘制上下文，不启动游戏、不读取运行时或正式存档。
 * 失败诊断：先检查节点可见与唯一选中态，再检查动作、滚动和命中，避免仅凭文字存在误判接线。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CompanyResearchDashboardViewsV1Test {
  @Test
  void sharedFixtureRoutesOverviewAndNewsActionsThroughCallerSink() {
    List<String> actual = new ArrayList<String>();
    CompanyResearchContentV1 overview =
        CompanyResearchFixtureContentV1.content(
            org.sectorbourse.ui.CompanyResearchSectionV1.OVERVIEW,
            false,
            1080,
            text -> text,
            actual::add);
    CompanyResearchContentV1.OverviewBlockV1 overviewBlock =
        (CompanyResearchContentV1.OverviewBlockV1) overview.blocks().get(0);
    overviewBlock.news().viewAllAction().run();
    for (CompanyResearchContentV1.NewsCardV1 card : overviewBlock.news().cards()) {
      card.openAction().run();
    }

    CompanyResearchContentV1 news =
        CompanyResearchFixtureContentV1.content(
            org.sectorbourse.ui.CompanyResearchSectionV1.NEWS,
            false,
            1080,
            text -> text,
            actual::add);
    CompanyResearchContentV1.NewsBoardBlockV1 board =
        (CompanyResearchContentV1.NewsBoardBlockV1) news.blocks().get(0);
    for (CompanyResearchContentV1.NewsFilterV1 filter : board.filters()) {
      filter.activation().run();
    }
    for (CompanyResearchContentV1.NewsCardV1 card : board.cards()) {
      card.openAction().run();
    }

    assertTrue(actual.contains("company.research.tab"));
    assertTrue(actual.contains("sxb.company.news.filter:operations"));
    assertTrue(actual.contains("sxb.company.news.open:q1"));
    assertTrue(actual.contains("sxb.company.news.open:risk-3"));
    for (String action : actual) {
      assertTrue(
          UiProductionDataChainV1.handlesAction(action),
          "company fixture emitted unregistered action: " + action);
    }
  }

  @Test
  void overviewShowsMetricsSignalCoverageAndWorkingNewsActions() {
    AtomicInteger viewAll = new AtomicInteger();
    AtomicInteger openNews = new AtomicInteger();
    CompanyResearchContentV1.OverviewBlockV1 block =
        CompanyResearchContentV1.overview(
            CompanyResearchContentV1.metrics(
                "",
                Arrays.asList(
                    metric("Last", "1,367.70", "Mining", CompanyResearchContentV1.ToneV1.FOCUS),
                    metric("Market cap", "13.68B", "", CompanyResearchContentV1.ToneV1.TEXT),
                    metric("Income", "513.00M", "+4.8%", CompanyResearchContentV1.ToneV1.POSITIVE),
                    metric(
                        "Reference", "1,688.00", "+23.4%", CompanyResearchContentV1.ToneV1.FOCUS))),
            new CompanyResearchContentV1.SignalPanelV1(
                "Operating & valuation signal",
                "Bullish",
                CompanyResearchContentV1.ToneV1.POSITIVE,
                92L,
                8L,
                "Bullish 92%",
                "Bearish 8%",
                Collections.singletonList(progress("Operating flash", "+171.00M", 0.82f)),
                Collections.singletonList(
                    new CompanyResearchContentV1.QuarterRowV1(
                        "206 Q1", "171.00M", "+10.3%", CompanyResearchContentV1.ToneV1.POSITIVE)),
                "Quarter snapshot",
                "Coverage 92.4%"),
            new CompanyResearchContentV1.CoveragePanelV1(
                "Operating coverage",
                "92.4%",
                0.924f,
                Arrays.asList(new CompanyResearchContentV1.StatV1("Markets", "6")),
                "Primary supply",
                "Ore, Metals",
                "Covered markets",
                Collections.singletonList("Acharnia"),
                "Coverage sources",
                Collections.singletonList(progress("Operations", "96%", 0.96f))),
            CompanyResearchContentV1.newsFeed(
                "Recent news",
                "View all >",
                viewAll::incrementAndGet,
                Collections.singletonList(
                    card("q1", "Quarterly brief", "Summary", openNews::incrementAndGet))));
    CompanyOverviewViewV1 view = new CompanyOverviewViewV1(820, 620, block);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(820, 620), context);
    root.paint(context);

    String painted = String.join("\n", context.texts());
    assertTrue(painted.contains("1,367.70"));
    assertTrue(painted.contains("Operating & valuation signal"));
    assertTrue(painted.contains("Operating coverage"));
    // 四季柱状图已按玩家反馈删除：归一化柱高既不等于真实金额，也解释不了利润来源。
    // 同一批事实改为可核对的周期/结果/环比文本表，避免面板空出一大块。
    assertFalse(painted.contains("Quarterly operating profit"));
    assertTrue(painted.contains("Quarter snapshot"));
    assertTrue(painted.contains("206 Q1"));
    assertTrue(painted.contains("171.00M"));
    assertTrue(painted.contains("+10.3%"));
    assertTrue(painted.contains("Coverage 92.4%"));
    assertTrue(painted.contains("Quarterly brief"));
    assertTrue(view.focusTargets().size() >= 2);
    assertNotNull(view.newsActionButtonForRow("q1"));

    UiNode viewAllButton = view.focusTargets().get(0);
    click(root, viewAllButton.bounds());
    assertEquals(1, viewAll.get());
    UiNode newsButton = view.focusTargets().get(1);
    click(root, newsButton.bounds());
    assertEquals(1, openNews.get());
    assertEquals(context.pushedClips().size(), context.popCount());
  }

  @Test
  void newsBoardKeepsOneSelectedFilterAndReachesLastCardByScrolling() {
    AtomicInteger operationsFilter = new AtomicInteger();
    AtomicInteger openLast = new AtomicInteger();
    List<CompanyResearchContentV1.NewsCardV1> cards =
        new ArrayList<CompanyResearchContentV1.NewsCardV1>();
    for (int index = 0; index < 18; index++) {
      cards.add(
          card(
              "news-" + index,
              "Headline " + index,
              "Summary " + index,
              index == 17 ? openLast::incrementAndGet : () -> {}));
    }
    CompanyResearchContentV1.NewsBoardBlockV1 block =
        CompanyResearchContentV1.newsBoard(
            "Company news",
            Arrays.asList(
                new CompanyResearchContentV1.NewsFilterV1("all", "All", true, true, () -> {}),
                new CompanyResearchContentV1.NewsFilterV1(
                    "operations", "Operations", false, true, operationsFilter::incrementAndGet),
                new CompanyResearchContentV1.NewsFilterV1("risk", "Risk", false, true, () -> {})),
            "Current period",
            cards,
            "No news");
    CompanyNewsBoardViewV1 view = new CompanyNewsBoardViewV1(720, 420, block);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(720, 420), context);
    root.paint(context);

    assertTrue(view.filterButton(0).isSelected());
    assertFalse(view.filterButton(1).isSelected());
    assertFalse(view.filterButton(2).isSelected());
    click(root, view.filterButton(1).bounds());
    assertEquals(1, operationsFilter.get());

    assertEquals(18, view.cardCount());
    assertNotNull(view.scrollView());
    assertTrue(view.scrollView().contentHeight() > view.scrollView().viewportBounds().height());
    view.scrollView().scrollTo(view.scrollView().contentHeight());
    root.layout(UiRect.viewport(720, 420), context);
    Button last = view.cardActionButton(17);
    assertTrue(last.bounds().isPositive());
    UiNode hit =
        root.hitTest(
            last.bounds().x() + last.bounds().width() * 0.5f,
            last.bounds().y() + last.bounds().height() * 0.5f);
    assertEquals(last, hit);
    click(root, last.bounds());
    assertEquals(1, openLast.get());
  }

  @Test
  void inspectorButtonsDriveTradeAndNewsWithoutSharingMutableState() {
    AtomicInteger trade = new AtomicInteger();
    AtomicInteger news = new AtomicInteger();
    CompanyInspectorContentV1 content =
        new CompanyInspectorContentV1(
            new CompanyInspectorContentV1.QuoteV1(
                "Trade snapshot",
                "Tradable",
                CompanyResearchContentV1.ToneV1.POSITIVE,
                "1,367.70",
                "+0.09%",
                CompanyResearchContentV1.ToneV1.POSITIVE,
                Arrays.asList(
                    new CompanyInspectorContentV1.KeyValueV1("Bid", "1,367.10"),
                    new CompanyInspectorContentV1.KeyValueV1("Ask", "1,368.30"),
                    new CompanyInspectorContentV1.KeyValueV1("Spread", "1.20"),
                    new CompanyInspectorContentV1.KeyValueV1("Tick", "12")),
                "Enter trade",
                true,
                trade::incrementAndGet),
            new CompanyInspectorContentV1.HoldingV1(
                "My position",
                "120 shares",
                0.18f,
                Arrays.asList(
                    new CompanyInspectorContentV1.KeyValueV1("Avg cost", "1,260.00"),
                    new CompanyInspectorContentV1.KeyValueV1("Market value", "164.12K")),
                "0.0012% ownership"),
            new CompanyInspectorContentV1.StatusV1(
                "Company status",
                "Listed",
                CompanyResearchContentV1.ToneV1.POSITIVE,
                Arrays.asList(
                    new CompanyInspectorContentV1.KeyValueV1("Lifecycle", "Active"),
                    new CompanyInspectorContentV1.KeyValueV1("Covered markets", "6")),
                "Coverage",
                "92.4%",
                0.924f,
                Collections.singletonList(
                    new CompanyInspectorContentV1.CoverageRowV1(
                        "Operations", "96%", 0.96f, CompanyResearchContentV1.ToneV1.INFO)),
                "View all news",
                true,
                news::incrementAndGet));
    CompanyInspectorViewV1 view = new CompanyInspectorViewV1(320, 700, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(320, 700), context);
    root.paint(context);

    String painted = String.join("\n", context.texts());
    assertTrue(painted.contains("Trade snapshot"));
    assertTrue(painted.contains("My position"));
    assertTrue(painted.contains("Company status"));
    assertTrue(view.quoteActionButton().isEnabled());
    assertTrue(view.statusActionButton().isEnabled());
    click(root, view.quoteActionButton().bounds());
    click(root, view.statusActionButton().bounds());
    assertEquals(1, trade.get());
    assertEquals(1, news.get());
  }

  @Test
  void newsDetailUsesSingleScrollableBodyAndExplicitCloseAction() {
    AtomicInteger closed = new AtomicInteger();
    String body = "First paragraph.\n\n" + repeat("Detailed market context and evidence. ", 40);
    CompanyResearchContentV1.NewsCardV1 card =
        new CompanyResearchContentV1.NewsCardV1(
            "long-news",
            "206-03-26",
            "Research",
            "Long company headline",
            body,
            "206 Q1",
            "Neutral",
            CompanyResearchContentV1.ToneV1.INFO);
    CompanyNewsDetailOverlayV1 overlay =
        new CompanyNewsDetailOverlayV1(680, 460, card, "Close", closed::incrementAndGet);
    UiRoot root = new UiRoot(overlay);
    for (UiNode target : overlay.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(680, 460), context);
    root.paint(context);

    assertTrue(
        overlay.scrollView().contentHeight() > overlay.scrollView().viewportBounds().height());
    assertTrue(
        context.texts().stream().anyMatch(value -> value.contains("Detailed market context")));
    click(root, overlay.closeButton().bounds());
    assertEquals(1, closed.get());
  }

  @Test
  void newsCardLookupProvidesModalFocusRestoreOpener() {
    CompanyResearchContentV1.NewsBoardBlockV1 block =
        CompanyResearchContentV1.newsBoard(
            "Company news",
            Collections.singletonList(
                new CompanyResearchContentV1.NewsFilterV1("all", "All", true, true, () -> {})),
            "Current period",
            Collections.singletonList(card("news-7", "Headline", "Summary", () -> {})),
            "No news");
    CompanyResearchViewV1 view =
        new CompanyResearchViewV1(
            720,
            480,
            new CompanyResearchContentV1(
                Collections.singletonList("News"),
                0,
                Collections.<CompanyResearchContentV1.BlockV1>singletonList(block),
                null),
            index -> {});
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(720, 480), context);
    root.paint(context);

    Button opener = view.newsActionButton("news-7").orElseThrow(AssertionError::new);
    root.requestFocus(opener);
    Button modalButton =
        new Button(
            UiStyle.fixed(120, 28),
            "Close",
            UiTextStyle.singleLine("default12", 15),
            UiTheme.defaults().colors().text(),
            ignored -> true);
    root.openLayer(UiLayerKindV1.MODAL, modalButton, UiRect.of(200, 180, 120, 28), opener);
    root.layout(UiRect.viewport(720, 480), context);
    assertEquals(modalButton, root.keyboardFocus());
    assertTrue(root.closeTopLayer().isPresent());
    assertFalse(root.hasModalLayer());
    assertEquals(opener, root.keyboardFocus());
  }

  private static CompanyResearchContentV1.MetricV1 metric(
      String label, String value, String caption, CompanyResearchContentV1.ToneV1 tone) {
    return new CompanyResearchContentV1.MetricV1(label, value, caption, tone);
  }

  private static CompanyResearchContentV1.ProgressItemV1 progress(
      String label, String value, float progress) {
    return new CompanyResearchContentV1.ProgressItemV1(
        label, value, progress, CompanyResearchContentV1.ToneV1.INFO);
  }

  private static CompanyResearchContentV1.NewsCardV1 card(
      String id, String title, String summary, Runnable openAction) {
    return new CompanyResearchContentV1.NewsCardV1(
        id,
        "206-03-26",
        "Operations",
        CompanyResearchContentV1.NewsCategoryV1.OPERATIONS,
        title,
        summary,
        summary + "\n\nSecond paragraph.",
        "Deep Anchor",
        "Bullish +1.2%",
        CompanyResearchContentV1.ToneV1.POSITIVE,
        Collections.<CompanyResearchContentV1.NewsHighlightV1>emptyList(),
        openAction);
  }

  private static String repeat(String text, int count) {
    StringBuilder result = new StringBuilder(text.length() * count);
    for (int index = 0; index < count; index++) {
      result.append(text);
    }
    return result.toString();
  }

  private static UiFrameworkTestSupport.RecordingRenderContext context() {
    return new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
  }

  private static void click(UiRoot root, UiRect bounds) {
    float x = bounds.x() + bounds.width() * 0.5f;
    float y = bounds.y() + bounds.height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(x, y, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(x, y, 0)));
  }
}
