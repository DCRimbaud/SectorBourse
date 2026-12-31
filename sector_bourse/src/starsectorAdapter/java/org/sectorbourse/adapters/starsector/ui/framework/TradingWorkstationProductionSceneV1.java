/*
 * 职责：用真实生产 Content/View 构造完整工作台场景，同时作为自动 inventory 与三视口证据的唯一内容来源。
 * 边界：只提供确定性展示 ViewModel 与真实控件路由，不读取游戏/存档，不实现业务规则或第二套布局。
 * 失败语义：任一构造出的交互控件未登记、事件处理器不存在或清单结构不闭合时由门禁直接失败。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;
import org.sectorbourse.ui.UiDataChainCollectorV1;
import org.sectorbourse.ui.UiDataChainInventoryV1;

/** 生产工作台共享场景：Presenter 与离屏预览消费同一 Content/View 声明。 */
public final class TradingWorkstationProductionSceneV1 {
  /** 真实控件动作出口；运行时注入 buttonPressed，预览注入无副作用记录器。 */
  @FunctionalInterface
  public interface ActionPortV1 {
    void press(String actionId);
  }

  /** 一个工作台区域的 retained 根及其 shell 坐标。 */
  public static final class SurfaceV1 {
    public final String id;
    public final String group;
    public final UiRect shellBounds;
    public final UiRoot root;

    SurfaceV1(String id, String group, UiRect shellBounds, UiRoot root) {
      this.id = id;
      this.group = group;
      this.shellBounds = shellBounds;
      this.root = root;
    }
  }

  /** 完整生产场景；所有区域均由生产 retained 类型与共享布局解析得到。 */
  public static final class SceneV1 {
    public final int width;
    public final int height;
    public final List<SurfaceV1> surfaces;

    SceneV1(int width, int height, List<SurfaceV1> surfaces) {
      this.width = width;
      this.height = height;
      this.surfaces = Collections.unmodifiableList(new ArrayList<SurfaceV1>(surfaces));
    }

    public SurfaceV1 surface(String id) {
      for (SurfaceV1 surface : surfaces) {
        if (surface.id.equals(id)) {
          return surface;
        }
      }
      throw new IllegalArgumentException("unknown production UI surface: " + id);
    }
  }

  // 预览和 inventory 只采集 retained 控件拓扑，不向宿主发出路由；仍校验动作 ID，避免无效路由混进清单。
  private static final ActionPortV1 NO_OP_ACTIONS =
      TradingWorkstationProductionSceneV1::ignorePreviewRoute;
  // 尚未开放或禁用中的入口只保留同一控件结构，任何误触都必须留在预览层内。
  private static final Runnable IGNORE_CALLBACK =
      TradingWorkstationProductionSceneV1::ignorePreviewCallback;
  private static final int POSITION_TABLE_LABEL_WIDTH = 72;

  private TradingWorkstationProductionSceneV1() {}

  private static void ignorePreviewRoute(String actionId) {
    Objects.requireNonNull(actionId, "actionId");
  }

  private static void ignorePreviewCallback() {
    return;
  }

  /**
   * 从真实生产 View 构造过程中自动汇总完整清单。
   *
   * <p>这里不维护第二份 ID 摘要：每个条目都来自 View 构造函数绑定到 Button/Tabs/Input/Slider/Table 的真实节点。
   */
  public static UiDataChainInventoryV1 productionInventory() {
    UiDataChainCollectorV1 collector = new UiDataChainCollectorV1();
    UiProductionDataChainV1.Scope scope = UiProductionDataChainV1.collect(collector);
    try {
      buildAllSurfaces(1920, 1080, NO_OP_ACTIONS);
    } finally {
      scope.close();
    }
    return collector.inventory();
  }

  /** 用生产布局与共享内容构建完整场景；预览和自动化测试直接布局这些 UiRoot。 */
  public static SceneV1 scene(int width, int height, ActionPortV1 actions) {
    return buildAllSurfaces(width, height, actions == null ? NO_OP_ACTIONS : actions);
  }

  /** 市场轨道共享不可变 Content 构建器；生产 Presenter 与证据场景共同调用。 */
  public static MarketRailContentV1 buildMarketRail(
      String title,
      String countText,
      String nameHeader,
      String priceHeader,
      String changeHeader,
      List<MarketRailContentV1.ActionV1> tabs,
      List<MarketRailContentV1.ActionV1> controls,
      RailScrollV1 scroll,
      List<MarketRailContentV1.RowV1> rows,
      String emptyMessage) {
    return MarketRailContentV1.builder()
        .title(title)
        .countText(countText)
        .columns(nameHeader, priceHeader, changeHeader)
        .tabs(tabs)
        .controls(controls)
        .scroll(scroll)
        .rows(rows)
        .emptyMessage(emptyMessage)
        .build();
  }

  /** 公司轨道共享不可变 Content 构建器；保留生产 Presenter 的搜索、筛选和滚动语义。 */
  public static CompanyRailContentV1 buildCompanyRail(
      String title,
      String countText,
      String nameHeader,
      String statusHeader,
      CompanyRailContentV1.SearchV1 search,
      List<CompanyRailContentV1.ActionV1> filters,
      List<CompanyRailContentV1.SelectionV1> selections,
      CompanyRailContentV1.ActionV1 clearAction,
      RailScrollV1 scroll,
      List<CompanyRailContentV1.RowV1> rows,
      String emptyMessage) {
    return CompanyRailContentV1.builder()
        .title(title)
        .countText(countText)
        .columns(nameHeader, statusHeader)
        .search(search)
        .filters(filters)
        .selections(selections)
        .clearAction(clearAction)
        .scroll(scroll)
        .rows(rows)
        .emptyMessage(emptyMessage)
        .build();
  }

  /** 票据容器共享构建器；运行时与证据使用相同表单/仓位卡组合。 */
  public static TradingTicketViewV1.Content ticketContent(
      TradingFormContentV1 form, TradingFormContentV1 positionCard, int positionCardHeight) {
    return new TradingTicketViewV1.Content(form, positionCard, positionCardHeight);
  }

  private static SceneV1 buildAllSurfaces(int width, int height, ActionPortV1 actions) {
    List<SurfaceV1> surfaces = new ArrayList<SurfaceV1>();
    TradingWorkstationLayoutV1 shell =
        TradingWorkstationLayoutV1.resolve(width, height, false, true, true, true);

    addSurface(
        surfaces, "shell.header", "shell", shell.header(), headerView(shell.header(), actions));
    addSurface(
        surfaces,
        "market.rail",
        "trading",
        shell.marketWatch(),
        new MarketRailViewV1(
            sizeWidth(shell.marketWatch()),
            sizeHeight(shell.marketWatch()),
            marketRailContent(actions)));
    addSurface(
        surfaces,
        "context.header",
        "trading",
        shell.quote(),
        new ContextHeaderViewV1(
            sizeWidth(shell.quote()), sizeHeight(shell.quote()), contextHeaderContent(actions)));
    addSurface(
        surfaces,
        "context.company",
        "company",
        shell.quote(),
        new ContextHeaderViewV1(
            sizeWidth(shell.quote()),
            sizeHeight(shell.quote()),
            companyContextHeaderContent(actions)));
    addSurface(
        surfaces,
        "price.chart",
        "trading",
        shell.chart(),
        new PriceChartViewV1(
            sizeWidth(shell.chart()), sizeHeight(shell.chart()), priceChartContent(actions)));
    addSurface(
        surfaces,
        "trading.ticket",
        "trading",
        shell.ticket(),
        new TradingTicketViewV1(
            sizeWidth(shell.ticket()), sizeHeight(shell.ticket()), tradingTicketContent(actions)));
    addSurface(
        surfaces,
        "market.screener.list",
        "markets",
        shell.chart(),
        new MarketScreenerViewV1(
            sizeWidth(shell.chart()),
            sizeHeight(shell.chart()),
            marketScreenerContent(actions, false)));
    addSurface(
        surfaces,
        "market.screener.heatmap",
        "markets",
        shell.chart(),
        new MarketScreenerViewV1(
            sizeWidth(shell.chart()),
            sizeHeight(shell.chart()),
            marketScreenerContent(actions, true)));
    addSurface(
        surfaces,
        "market.inspector",
        "markets",
        shell.ticket(),
        new ReadOnlyDataViewV1(
            sizeWidth(shell.ticket()),
            sizeHeight(shell.ticket()),
            marketInspectorContent(actions)));
    addSurface(
        surfaces,
        "orders.page",
        "orders",
        shell.chart(),
        new OrdersDashboardViewV1(
            sizeWidth(shell.chart()), sizeHeight(shell.chart()), ordersDashboardContent(actions)));
    addSurface(
        surfaces,
        "orders.side",
        "orders",
        shell.ticket(),
        new OrdersInspectorViewV1(
            sizeWidth(shell.ticket()),
            sizeHeight(shell.ticket()),
            ordersInspectorContent(actions)));
    addSurface(
        surfaces,
        "account.page",
        "account",
        shell.chart(),
        new ReadOnlyDataViewV1(
            sizeWidth(shell.chart()), sizeHeight(shell.chart()), accountPageContent(actions)));
    addSurface(
        surfaces,
        "account.calendar.page",
        "account",
        shell.chart(),
        new ReadOnlyDataViewV1(
            sizeWidth(shell.chart()),
            sizeHeight(shell.chart()),
            accountCalendarPageContent(actions)));
    addSurface(
        surfaces,
        "porthole.page",
        "porthole",
        shell.chart(),
        new PortholeDeckViewV1(
            sizeWidth(shell.chart()), sizeHeight(shell.chart()), portholeDeckContent(actions)));
    addSurface(
        surfaces,
        "account.ticket",
        "account",
        shell.ticket(),
        new TradingPanelViewV1(
            sizeWidth(shell.ticket()),
            sizeHeight(shell.ticket()),
            accountTicketContent(actions),
            10,
            6));
    addSurface(
        surfaces,
        "company.rail",
        "company",
        shell.marketWatch(),
        new CompanyRailViewV1(
            sizeWidth(shell.marketWatch()),
            sizeHeight(shell.marketWatch()),
            companyRailContent(actions)));
    addSurface(
        surfaces,
        "company.research",
        "company",
        shell.chart(),
        new CompanyResearchViewV1(
            sizeWidth(shell.chart()),
            sizeHeight(shell.chart()),
            companyResearchContent(),
            index -> actions.press("company.research.tab")));
    addSurface(
        surfaces,
        "company.side",
        "company",
        shell.ticket(),
        new CompanyInspectorViewV1(
            sizeWidth(shell.ticket()),
            sizeHeight(shell.ticket()),
            companyInspectorContent(actions)));
    addSurface(
        surfaces,
        "diagnostics.page",
        "diagnostics",
        shell.chart(),
        new ReadOnlyDataViewV1(
            sizeWidth(shell.chart()), sizeHeight(shell.chart()), diagnosticsPageContent()));
    addSurface(
        surfaces,
        "diagnostics.side",
        "diagnostics",
        shell.ticket(),
        new TradingPanelViewV1(
            sizeWidth(shell.ticket()),
            sizeHeight(shell.ticket()),
            diagnosticsSideContent(actions),
            10,
            6));
    addSurface(
        surfaces,
        "watchlist.toggles",
        "overlay",
        shell.marketWatch(),
        watchlistToggleView(shell.marketWatch(), actions));
    addSurface(
        surfaces,
        "overlay.exit-plan.trailing",
        "overlay",
        UiRect.viewport(width, height),
        overlayRoot(
            width,
            height,
            new TradingOverlayPanelV1(
                TradingOverlayPanelV1.exitPlanWidthFor(width),
                TradingOverlayPanelV1.exitPlanHeightFor(height),
                exitPlanContent(actions, true),
                10,
                6)));
    addSurface(
        surfaces,
        "overlay.exit-plan.fixed",
        "overlay",
        UiRect.viewport(width, height),
        overlayRoot(
            width,
            height,
            new TradingOverlayPanelV1(
                TradingOverlayPanelV1.exitPlanWidthFor(width),
                TradingOverlayPanelV1.exitPlanHeightFor(height),
                exitPlanContent(actions, false),
                10,
                6)));
    addSurface(
        surfaces,
        "overlay.numeric-input",
        "overlay",
        UiRect.viewport(width, height),
        overlayRoot(
            width,
            height,
            new NumericInputModalV1(
                NumericInputModalV1.panelWidthFor(width),
                NumericInputModalV1.panelHeightFor(height),
                numericInputContent(actions))));
    addSurface(
        surfaces,
        "overlay.company-migration",
        "overlay",
        UiRect.viewport(width, height),
        overlayRoot(
            width,
            height,
            new TradingOverlayPanelV1(
                TradingOverlayPanelV1.modalWidthFor(width),
                TradingOverlayPanelV1.compactModalHeightFor(height),
                companyMigrationContent(actions),
                10,
                6)));
    addSurface(
        surfaces,
        "overlay.company-filter",
        "overlay",
        UiRect.viewport(width, height),
        overlayRoot(
            width,
            height,
            new CompanyFilterPopoverV1(
                240,
                172,
                "势力",
                UiProductionDataChainV1.COMPANY_FILTER_OPTION_BINDING,
                Arrays.asList(
                    new CompanyFilterPopoverV1.OptionV1(
                        "", "全部势力", true, () -> actions.press("sxb.company.faction.select:")),
                    new CompanyFilterPopoverV1.OptionV1(
                        "hegemony",
                        "霸主",
                        false,
                        () -> actions.press("sxb.company.faction.select:hegemony")),
                    new CompanyFilterPopoverV1.OptionV1(
                        "persean",
                        "英仙座联盟",
                        false,
                        () -> actions.press("sxb.company.faction.select:persean"))))));
    addSurface(
        surfaces,
        "overlay.market-ranking",
        "overlay",
        UiRect.viewport(width, height),
        overlayRoot(
            width,
            height,
            new MarketRankingOverlayPanelV1(
                MarketRankingOverlayPanelV1.widthFor(width),
                MarketRankingOverlayPanelV1.heightFor(
                    height, marketScreenerContent(actions, true).rows().size()),
                marketScreenerContent(actions, true),
                "关闭",
                () -> actions.press("sxb.market.ranking.close"),
                () -> actions.press("sxb.market.ranking.close"))));
    return new SceneV1(width, height, surfaces);
  }

  private static void addSurface(
      List<SurfaceV1> output,
      String id,
      String group,
      TradingWorkstationLayoutV1.Bounds bounds,
      UiNode view) {
    addSurface(
        output,
        id,
        group,
        UiRect.of(
            Math.max(0, bounds.x()),
            Math.max(0, bounds.y()),
            Math.max(1, bounds.width()),
            Math.max(1, bounds.height())),
        new UiRoot(view));
  }

  private static void addSurface(
      List<SurfaceV1> output, String id, String group, UiRect bounds, UiRoot root) {
    output.add(new SurfaceV1(id, group, Objects.requireNonNull(bounds, "bounds"), root));
  }

  private static UiRoot overlayRoot(int width, int height, UiNode overlay) {
    UiRoot root = new UiRoot(new TradingModalScrimV1());
    UiRect viewport = UiRect.viewport(width, height);
    root.layout(viewport);
    MeasureResult overlayMeasure =
        overlay.measure(MeasureSpec.unspecified(), MeasureSpec.unspecified());
    float overlayWidth = Math.max(1, overlayMeasure.width());
    float overlayHeight = Math.max(1, overlayMeasure.height());
    float x = (width - overlayWidth) * 0.5f;
    float y = (height - overlayHeight) * 0.5f;
    root.openLayer(
        UiLayerKindV1.MODAL, overlay, UiRect.hostBounds(x, y, overlayWidth, overlayHeight), null);
    return root;
  }

  private static TradingWorkstationHeaderViewV1 headerView(
      TradingWorkstationLayoutV1.Bounds bounds, ActionPortV1 actions) {
    List<TradingNavigationViewV1.Item> primary =
        Arrays.asList(
            navItem("instrument", "交易", true, actions),
            navItem("markets", "行情", false, actions),
            navItem("orders", "订单", false, actions),
            navItem("account", "账户", false, actions),
            navItem("company-research", "公司", false, actions));
    TradingNavigationViewV1.Item porthole = navItem("porthole", "舷窗", false, actions);
    TradingNavigationViewV1.Item tradeDirector =
        new TradingNavigationViewV1.Item(
            "trade-director",
            "交易总监",
            false,
            false,
            TradingWorkstationProductionSceneV1::ignorePreviewCallback);
    TradingNavigationViewV1.Item index =
        new TradingNavigationViewV1.Item(
            "index",
            "指数",
            false,
            false,
            TradingWorkstationProductionSceneV1::ignorePreviewCallback);
    TradingWorkstationHeaderViewV1.Navigation navigation =
        new TradingWorkstationHeaderViewV1.Navigation(
            primary,
            porthole,
            tradeDirector,
            index,
            Arrays.asList(
                new SectorBreadthTableViewV1.EntryV1(
                    "农业", "+0.06%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "水产", "-0.12%", SectorBreadthTableViewV1.ToneV1.NEGATIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "采矿", "+0.70%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "精炼", "+0.20%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "能源加工", "+0.31%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "重工业", "-0.44%", SectorBreadthTableViewV1.ToneV1.NEGATIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "消费品", "+0.18%", SectorBreadthTableViewV1.ToneV1.POSITIVE),
                new SectorBreadthTableViewV1.EntryV1(
                    "服务", "-0.03%", SectorBreadthTableViewV1.ToneV1.NEGATIVE)));
    return new TradingWorkstationHeaderViewV1(
        sizeWidth(bounds),
        sizeHeight(bounds),
        new TradingWorkstationHeaderViewV1.Content(
            "206-03-14",
            "10:30",
            Arrays.asList(
                new TradingWorkstationHeaderViewV1.FundsMetricV1("净资产", "1.24M cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1("现金余额", "824.20K cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1("总负债", "0.00 cr"),
                new TradingWorkstationHeaderViewV1.FundsMetricV1("可用保证金", "612.40K cr")),
            "关闭 [ESC]",
            () -> actions.press("sxb.close"),
            navigation));
  }

  private static TradingNavigationViewV1.Item navItem(
      String id, String label, boolean selected, ActionPortV1 actions) {
    return new TradingNavigationViewV1.Item(
        id, label, true, selected, () -> actions.press("sxb.workspace:" + id));
  }

  private static MarketRailContentV1 marketRailContent(ActionPortV1 actions) {
    List<MarketRailContentV1.ActionV1> tabs =
        Arrays.asList(
            railAction("sxb.asset.filter.WATCHLIST", "自选", true, actions),
            railAction("sxb.asset.filter.STOCKS", "股票", false, actions),
            railAction("sxb.asset.filter.POSITIONS", "持仓", false, actions));
    List<MarketRailContentV1.ActionV1> controls =
        Arrays.asList(
            railAction("sxb.market.sort.change", "涨跌", true, actions),
            railAction("sxb.market.sort.market_cap", "市值", false, actions),
            railAction("sxb.market.group.faction", "势力", true, actions),
            railAction("sxb.market.period.cycle", "周涨跌 >", false, actions));
    List<MarketRailContentV1.RowV1> rows = new ArrayList<MarketRailContentV1.RowV1>();
    String[] names = {"科尔文材料集团", "晶格材料集团", "哈尔登民生集团", "三相基因集团"};
    String[] tickers = {"CMG", "LAT", "HAL", "TRI"};
    for (int index = 0; index < names.length; index++) {
      String instrumentId = "instrument-" + index;
      int nameColor =
          PlayerFactionColorPresetV1.values()[index % PlayerFactionColorPresetV1.values().length]
              .argb();
      rows.add(
          new MarketRailContentV1.RowV1(
              instrumentId,
              names[index],
              "1367.70",
              "势力 " + (index + 1) + " · " + tickers[index],
              index % 2 == 0 ? "+1.20%" : "-0.48%",
              index % 2 == 0
                  ? MarketRailContentV1.ToneV1.POSITIVE
                  : MarketRailContentV1.ToneV1.NEGATIVE,
              "股票",
              MarketRailContentV1.ToneV1.ACCENT,
              index == 0,
              index < 2,
              nameColor,
              () -> actions.press("sxb.select-market:" + instrumentId),
              () -> actions.press("sxb.watchlist.toggle:" + instrumentId)));
    }
    return buildMarketRail(
        "自选行情",
        "82",
        "公司",
        "最新",
        "周期",
        tabs,
        controls,
        new RailScrollV1(0, rows.size(), 8, TradingWorkstationProductionSceneV1::ignoreScrollRows),
        rows,
        "自选列表为空。");
  }

  private static MarketRailContentV1.ActionV1 railAction(
      String id, String label, boolean selected, ActionPortV1 actions) {
    return new MarketRailContentV1.ActionV1(
        id,
        label,
        true,
        selected,
        selected ? MarketRailContentV1.ToneV1.ACCENT : MarketRailContentV1.ToneV1.MUTED,
        () -> actions.press(id));
  }

  private static CompanyRailContentV1 companyRailContent(ActionPortV1 actions) {
    CompanyRailContentV1.SearchV1 search =
        new CompanyRailContentV1.SearchV1(
            "company-rail-search",
            "",
            "搜索公司、行业或势力",
            "查找",
            true,
            () -> actions.press("sxb.company.search.apply"),
            value -> actions.press("sxb.company.search.change"),
            value -> actions.press("sxb.company.search.apply"),
            () -> actions.press("sxb.company.search.cancel"));
    List<CompanyRailContentV1.ActionV1> filters =
        Arrays.asList(
            companyFilter("sxb.company.faction.cycle", "势力", false, actions),
            companyFilter("sxb.company.industry.cycle", "行业", false, actions),
            companyFilter("sxb.company.status.cycle", "状态", true, actions));
    List<CompanyRailContentV1.SelectionV1> selections =
        Collections.singletonList(
            new CompanyRailContentV1.SelectionV1(
                "faction", "势力", "霸主", CompanyRailContentV1.ToneV1.ACCENT));
    List<CompanyRailContentV1.RowV1> rows =
        Arrays.asList(
            new CompanyRailContentV1.RowV1(
                "instrument:0",
                "科尔文材料集团",
                "上市",
                CompanyRailContentV1.ToneV1.SUCCESS,
                true,
                PlayerFactionColorPresetV1.PURPLE.argb(),
                () -> actions.press("sxb.select-market:instrument:0")),
            new CompanyRailContentV1.RowV1(
                "catalog:1",
                "晶格材料集团",
                "已暂停",
                CompanyRailContentV1.ToneV1.WARNING,
                false,
                PlayerFactionColorPresetV1.CYAN.argb(),
                () -> actions.press("sxb.select-company-catalog:catalog:1")));
    return buildCompanyRail(
        "公司",
        "82",
        "公司",
        "状态",
        search,
        filters,
        selections,
        companyFilter("company-clear-filters", "清除", false, actions),
        new RailScrollV1(0, rows.size(), 8, TradingWorkstationProductionSceneV1::ignoreScrollRows),
        rows,
        "没有匹配公司。");
  }

  private static CompanyRailContentV1.ActionV1 companyFilter(
      String id, String label, boolean selected, ActionPortV1 actions) {
    return new CompanyRailContentV1.ActionV1(
        id,
        label,
        true,
        selected,
        selected ? CompanyRailContentV1.ToneV1.ACCENT : CompanyRailContentV1.ToneV1.MUTED,
        () -> actions.press(id));
  }

  private static void ignoreScrollRows(int ignored) {
    return;
  }

  private static ContextHeaderContentV1 contextHeaderContent(ActionPortV1 actions) {
    return ContextHeaderContentV1.builder()
        .leading("科尔文材料集团 · 材料", ContextHeaderContentV1.ToneV1.ACCENT)
        .leadingHighlights(
            new UiTextHighlightV1("科尔文材料集团", PlayerFactionColorPresetV1.PURPLE.argb()))
        .trailing("1367.70", "+24.10 +1.80%", ContextHeaderContentV1.ToneV1.POSITIVE)
        .detail(
            "买价 1367.10  卖价 1368.30  价差 1.20  现金 824.20K cr", ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight("持仓 100  均价 1326.00  风险健康", ContextHeaderContentV1.ToneV1.SUCCESS)
        .action(
            new ContextHeaderContentV1.ActionV1(
                "context-watchlist-toggle",
                "移除自选",
                true,
                false,
                ContextHeaderContentV1.ToneV1.INFO,
                () -> actions.press("sxb.watchlist.toggle")))
        .build();
  }

  private static ContextHeaderContentV1 companyContextHeaderContent(ActionPortV1 actions) {
    return ContextHeaderContentV1.builder()
        .leading("公司研究 · 科尔文材料集团", ContextHeaderContentV1.ToneV1.ACCENT)
        .leadingHighlights(
            new UiTextHighlightV1("科尔文材料集团", PlayerFactionColorPresetV1.PURPLE.argb()))
        .trailing("目录已绑定", "可复核迁移", ContextHeaderContentV1.ToneV1.INFO)
        .detail("所属势力 英仙座  行业 材料  上市状态 正常  覆盖市场 6", ContextHeaderContentV1.ToneV1.MUTED)
        .action(
            new ContextHeaderContentV1.ActionV1(
                "sxb.company.migration.review",
                "复核迁移",
                true,
                false,
                ContextHeaderContentV1.ToneV1.WARNING,
                () -> actions.press("sxb.company.migration.review")))
        .build();
  }

  private static MarketScreenerContentV1 marketScreenerContent(
      ActionPortV1 actions, boolean heatmap) {
    List<MarketScreenerContentV1.ActionV1> toolbar =
        new ArrayList<MarketScreenerContentV1.ActionV1>();
    if (heatmap) {
      toolbar.add(screenerAction("market-heat-scope-industry", "行业", true, actions));
      toolbar.add(screenerAction("market-heat-scope-company", "公司", false, actions));
      toolbar.add(screenerAction("market-open-ranking", "板块排行", false, actions));
      toolbar.add(screenerAction("market-industry-filter", "行业", false, actions));
    }
    toolbar.addAll(
        Arrays.asList(
            screenerAction("market-sort-change", "涨跌", true, actions),
            screenerAction("market-sort-cap", "市值", false, actions),
            screenerAction("market-group-faction", "势力", true, actions),
            screenerAction("market-period", "周涨跌 >", false, actions),
            screenerAction("market-clear-sector", "清除行业", false, actions)));
    MarketScreenerContentV1.PagerV1 pager =
        new MarketScreenerContentV1.PagerV1(
            "页 1/4",
            "<",
            ">",
            false,
            true,
            () -> actions.press("sxb.market.screener.page.previous"),
            () -> actions.press("sxb.market.screener.page.next"));
    List<MarketScreenerContentV1.ColumnV1> columns =
        Arrays.asList(
            new MarketScreenerContentV1.ColumnV1("公司", 0.35f, 120, UiTextAlignment.LEFT),
            new MarketScreenerContentV1.ColumnV1("行业", 0.2f, 80, UiTextAlignment.LEFT),
            new MarketScreenerContentV1.ColumnV1("涨跌", 0.2f, 80, UiTextAlignment.RIGHT),
            new MarketScreenerContentV1.ColumnV1("状态", 0.25f, 90, UiTextAlignment.LEFT));
    List<MarketScreenerContentV1.RowV1> rows =
        Arrays.asList(
            new MarketScreenerContentV1.RowV1(
                "instrument:0",
                Arrays.asList("科尔文材料集团", "材料", "+1.80%", "上市"),
                MarketScreenerContentV1.ToneV1.POSITIVE,
                0,
                "科尔文材料集团",
                PlayerFactionColorPresetV1.PURPLE.argb()),
            new MarketScreenerContentV1.RowV1(
                "sector:mining",
                Arrays.asList("采矿", "采矿", "+0.70%", "18 家"),
                MarketScreenerContentV1.ToneV1.POSITIVE));
    List<MarketScreenerContentV1.HeatmapTileV1> tiles =
        Arrays.asList(
            new MarketScreenerContentV1.HeatmapTileV1(
                "sector:mining",
                "采矿",
                "+0.70%",
                "上涨 18 下跌 9 平盘 2",
                "领涨 晶格材料集团 +4.80%",
                MarketScreenerContentV1.ToneV1.POSITIVE,
                0.62f,
                true,
                "晶格材料集团",
                PlayerFactionColorPresetV1.CYAN.argb()),
            new MarketScreenerContentV1.HeatmapTileV1(
                "sector:consumer",
                "消费品",
                "-2.10%",
                "上涨 3 下跌 3 平盘 0",
                "领涨 天工集团 -2.10%",
                MarketScreenerContentV1.ToneV1.NEGATIVE,
                0.44f,
                false,
                "天工集团",
                PlayerFactionColorPresetV1.BLUE.argb()));
    return MarketScreenerContentV1.builder("列表", "热力图")
        .selectedView(
            heatmap ? MarketScreenerContentV1.ViewV1.HEATMAP : MarketScreenerContentV1.ViewV1.LIST,
            index -> actions.press("sxb.market.screener.view:" + index))
        .toolbar(toolbar)
        .summary("82 家上市公司  上涨 51  下跌 27  平盘 4", "观察周期 周涨跌  板块表现")
        .breadth(51, 27, 4)
        .list(
            heatmap ? "板块排行" : "行情列表",
            columns,
            rows,
            heatmap ? "sector:mining" : "instrument:0",
            (row, index) ->
                actions.press(
                    (row.rowId().startsWith("sector:")
                            ? "sxb.market.screener.sector:"
                            : "sxb.market.screener.select:")
                        + row.rowId()))
        .heatmap(
            "板块热度 · 周涨跌",
            heatmap ? tiles : Collections.<MarketScreenerContentV1.HeatmapTileV1>emptyList(),
            sectorId -> actions.press("sxb.market.screener.sector:" + sectorId))
        .pager(pager)
        .emptyMessage("当前筛选没有可比较公司。")
        .footnote("")
        .build();
  }

  private static MarketScreenerContentV1.ActionV1 screenerAction(
      String id, String label, boolean selected, ActionPortV1 actions) {
    String route =
        "market-heat-scope-industry".equals(id)
            ? "sxb.market.heatmap.industry"
            : "market-heat-scope-company".equals(id)
                ? "sxb.market.heatmap.company"
                : "market-open-ranking".equals(id)
                    ? "sxb.market.ranking.open"
                    : "market-industry-filter".equals(id)
                        ? "sxb.market.industry.filter"
                        : "market-sort-change".equals(id)
                            ? "sxb.market.sort.change"
                            : "market-sort-cap".equals(id)
                                ? "sxb.market.sort.market_cap"
                                : "market-group-faction".equals(id)
                                    ? "sxb.market.group.faction"
                                    : "market-period".equals(id)
                                        ? "sxb.market.period.cycle"
                                        : "sxb.market.screener.clear_sector";
    return new MarketScreenerContentV1.ActionV1(
        id, label, true, selected, () -> actions.press(route));
  }

  private static PriceChartContentV1 priceChartContent(ActionPortV1 actions) {
    List<PriceChartContentV1.ActionV1> controls = new ArrayList<PriceChartContentV1.ActionV1>();
    for (String period : Arrays.asList("DAY", "WEEK", "MONTH", "YEAR")) {
      controls.add(
          chartAction(
              "sxb.chart.period." + period,
              period,
              PriceChartContentV1.ToneV1.MUTED,
              PriceChartContentV1.AlignmentV1.LEFT,
              actions));
    }
    addChartAction(
        controls, "sxb.chart.mode.cycle", "K线", PriceChartContentV1.AlignmentV1.RIGHT, actions);
    addChartAction(
        controls, "sxb.chart.follow", "最新", PriceChartContentV1.AlignmentV1.RIGHT, actions);
    for (String range : Arrays.asList("1m", "3m", "1y", "all")) {
      addChartAction(
          controls,
          "sxb.chart.range." + range,
          range.toUpperCase(java.util.Locale.ROOT),
          PriceChartContentV1.AlignmentV1.RIGHT,
          actions);
    }
    addChartAction(
        controls, "sxb.chart.reset", "复位", PriceChartContentV1.AlignmentV1.RIGHT, actions);
    addChartAction(
        controls,
        "sxb.chart.indicator.cycle",
        "指标",
        PriceChartContentV1.AlignmentV1.RIGHT,
        actions);
    addChartAction(
        controls, "sxb.chart.indicator.kdj", "KDJ", PriceChartContentV1.AlignmentV1.RIGHT, actions);
    addChartAction(
        controls,
        "sxb.chart.indicator.macd",
        "MACD",
        PriceChartContentV1.AlignmentV1.RIGHT,
        actions);
    addChartAction(
        controls,
        "sxb.chart.indicator.volume",
        "量",
        PriceChartContentV1.AlignmentV1.RIGHT,
        actions);
    addChartAction(
        controls, "sxb.chart.period.cycle", "周期", PriceChartContentV1.AlignmentV1.RIGHT, actions);
    PriceChartContentV1.CopyV1 copy =
        new PriceChartContentV1.CopyV1() {
          @Override
          public String instrumentName() {
            return "科尔文材料集团";
          }

          @Override
          public int instrumentNameColorArgb() {
            return PlayerFactionColorPresetV1.PURPLE.argb();
          }

          @Override
          public String periodLabel() {
            return "日";
          }

          @Override
          public String ohlcHeader(PriceChartContentV1.FrameV1 frame) {
            return "开 1326.00 高 1368.30 低 1320.10 收 1367.70";
          }

          @Override
          public String readout(PriceChartContentV1.FrameV1 frame) {
            return "MA5 1340.00  MA10 1328.00  MA20 1302.00";
          }

          @Override
          public String indicatorLegend(PriceChartContentV1.FrameV1 frame) {
            return "";
          }

          @Override
          public String priceLabel(long raw) {
            return "1367.70";
          }

          @Override
          public String dateLabel(long dayId, long tick) {
            return "206-03-14";
          }

          @Override
          public String overlayLabel(
              org.sectorbourse.ui.PriceChartOverlayProjectionV1.Kind kind, long priceRaw) {
            return "最新 1367.70";
          }
        };
    PriceChartProjectedSeriesV1.CandleV1 candle =
        PriceChartProjectedSeriesV1.CandleV1.of(
            2060314L,
            0L,
            2060314L,
            52L,
            1326L * 10_000L,
            1368L * 10_000L,
            1320L * 10_000L,
            1367L * 10_000L,
            12_500L);
    return PriceChartContentV1.builder(copy)
        .mode(PriceChartContentV1.ModeV1.CANDLE)
        .indicator(PriceChartIndicatorV1.MACD)
        .volumeVisible(true)
        .candles(Collections.singletonList(candle))
        .actions(controls)
        .watchlistAction(
            chartAction(
                "sxb.watchlist.toggle",
                "移除自选",
                PriceChartContentV1.ToneV1.INFO,
                PriceChartContentV1.AlignmentV1.RIGHT,
                actions))
        .initialViewport(PriceChartViewportV1.initial(1))
        .leftToolbarCaption("周期")
        .rightToolbarCaption("工具")
        .helpText("Ctrl+滚轮 双轴 · Shift+滚轮 X轴 · 滚轮 Y轴 · 拖动")
        .build();
  }

  private static void addChartAction(
      List<PriceChartContentV1.ActionV1> output,
      String id,
      String label,
      PriceChartContentV1.AlignmentV1 alignment,
      ActionPortV1 actions) {
    output.add(chartAction(id, label, PriceChartContentV1.ToneV1.INFO, alignment, actions));
  }

  private static PriceChartContentV1.ActionV1 chartAction(
      String id,
      String label,
      PriceChartContentV1.ToneV1 tone,
      PriceChartContentV1.AlignmentV1 alignment,
      ActionPortV1 actions) {
    return new PriceChartContentV1.ActionV1(
        id, label, true, false, tone, alignment, () -> actions.press(id));
  }

  private static TradingTicketViewV1.Content tradingTicketContent(ActionPortV1 actions) {
    // 仓位卡已改为结构化指标行与分段比例按钮；场景高度必须同步到运行时预算，
    // 否则竖直压缩会把文字裁成半行，三视口证据也会误报为内容截断。
    return ticketContent(ticketFormContent(actions), positionCardContent(actions), 208);
  }

  private static TradingFormContentV1 ticketFormContent(ActionPortV1 actions) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(formText("下单票据"));
    blocks.add(
        TradingFormContentV1.row(
            30,
            5,
            formAction("ticket-buy", "做多", true, "sxb.ticket.side.buy", actions),
            formAction("ticket-sell", "做空", false, "sxb.ticket.side.sell", actions)));
    blocks.add(
        TradingFormContentV1.row(
            28,
            5,
            formAction(
                "ticket-financing", "融资保证金 2.0x", true, "sxb.ticket.financing.toggle", actions),
            TradingFormContentV1.sliderCell(
                new TradingFormContentV1.SliderSpecV1(
                    "ticket-leverage-slider",
                    2,
                    10,
                    1,
                    4,
                    TradingSliderV1.evenMarkers(2, 10, 4),
                    TradingFormContentV1.ToneV1.ACCENT,
                    true,
                    (value, committed) -> actions.press("sxb.ticket.financing.leverage")),
                1.7f,
                80)));
    blocks.add(
        TradingFormContentV1.row(
            28,
            5,
            formAction("ticket-mode-market", "市价", true, "sxb.ticket.mode.market", actions),
            formAction("ticket-mode-limit", "限价", false, "sxb.ticket.mode.limit", actions)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            5,
            formAction("ticket-quantity-minus", "-", false, "sxb.ticket.quantity.minus", actions),
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "ticket-quantity-input",
                    "100",
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    true,
                    inputListener("sxb.ticket.quantity.input", actions),
                    null),
                2.4f,
                70),
            formAction("ticket-quantity-plus", "+", false, "sxb.ticket.quantity.plus", actions)));
    blocks.add(
        TradingFormContentV1.row(
            28,
            0,
            formAction("ticket-quantity-max", "最大", false, "sxb.ticket.quantity.fill", actions)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            5,
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "ticket-price-input",
                    "1367.70",
                    "0.00",
                    TextInputStateV1.ModeV1.POSITIVE_DECIMAL,
                    true,
                    inputListener("sxb.ticket.price.input", actions),
                    null),
                2.4f,
                80),
            formAction("ticket-price-minus", "-", false, "sxb.ticket.price.minus", actions),
            formAction("ticket-price-plus", "+", false, "sxb.ticket.price.plus", actions)));
    blocks.add(
        TradingFormContentV1.row(
            28,
            0,
            formAction("ticket-price-last", "最新价", false, "sxb.ticket.price.last", actions)));
    blocks.add(
        TradingFormContentV1.row(
            28,
            4,
            formAction("ticket-execution-auto", "智能执行", true, "sxb.ticket.auto_batch", actions),
            formAction("ticket-execution-day", "DAY", false, "sxb.ticket.tif.day", actions),
            formAction("ticket-execution-gtc", "GTC", false, "sxb.ticket.tif.gtc", actions)));
    blocks.add(formText("预计成交额 136.77K cr · 可用现金 824.20K cr"));
    blocks.add(
        TradingFormContentV1.row(
            34, 0, formAction("ticket-submit", "预览订单", true, "sxb.ticket.preview", actions)));
    blocks.add(
        TradingFormContentV1.row(
            28, 0, formAction("ticket-sell-all", "平掉全部仓位", true, "sxb.sell_all.market", actions)));
    return new TradingFormContentV1(blocks);
  }

  private static TradingFormContentV1 positionCardContent(ActionPortV1 actions) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        positionTableRow(
            "当前仓位",
            "多",
            TradingFormContentV1.ToneV1.POSITIVE,
            "数量",
            "100 股",
            TradingFormContentV1.ToneV1.TEXT));
    blocks.add(
        positionTableRow(
            "盈亏",
            "+4.17K cr",
            TradingFormContentV1.ToneV1.POSITIVE,
            "回报率",
            "+6.29%",
            TradingFormContentV1.ToneV1.POSITIVE));
    blocks.add(
        positionTableRow(
            "保证金",
            "68.39K cr",
            TradingFormContentV1.ToneV1.TEXT,
            "杠杆",
            "2.00x",
            TradingFormContentV1.ToneV1.TEXT));
    blocks.add(
        positionTableRow(
            "保证金率",
            "184.20%",
            TradingFormContentV1.ToneV1.TEXT,
            "强平价",
            "无",
            TradingFormContentV1.ToneV1.TEXT));
    blocks.add(
        positionTableRow(
            "开仓价",
            "1326.00",
            TradingFormContentV1.ToneV1.TEXT,
            "标记价",
            "1367.70",
            TradingFormContentV1.ToneV1.TEXT));
    blocks.add(
        TradingFormContentV1.row(
            20,
            6,
            positionTableLabel("自动退出"),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.BODY,
                TradingFormContentV1.ToneV1.INFO,
                "止盈 1535.00 +12.23%",
                1f,
                120,
                UiTextAlignment.LEFT)));
    blocks.add(TradingFormContentV1.divider());
    blocks.add(
        TradingFormContentV1.row(
            26,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    "平仓",
                    0.6f,
                    36,
                    UiTextAlignment.LEFT)
                .withFixedWidth(POSITION_TABLE_LABEL_WIDTH),
            formAction(
                "position-close-ratio-25", "25%", false, "sxb.position.close.ratio.25", actions),
            formAction(
                "position-close-ratio-50", "50%", false, "sxb.position.close.ratio.50", actions),
            formAction(
                "position-close-ratio-75", "75%", false, "sxb.position.close.ratio.75", actions),
            formAction(
                "position-close-ratio-100", "全部", true, "sxb.position.close.ratio.100", actions)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            formAction(
                "position-card-left-action", "自动退出", true, "sxb.position.exit_plan", actions),
            formAction("position-card-close", "填入平仓单", true, "sxb.position.close", actions)));
    return new TradingFormContentV1(blocks);
  }

  private static TradingFormContentV1 exitPlanContent(ActionPortV1 actions, boolean trailing) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(formText("仓位止盈 / 止损计划"));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            "仅在触发后提交退出订单。"));
    blocks.add(
        TradingFormContentV1.row(
            32,
            4,
            formAction(
                "exit-plan-mode-TAKE_PROFIT",
                "固定止盈",
                false,
                "sxb.exit.plan.mode.TAKE_PROFIT",
                actions),
            formAction(
                "exit-plan-mode-STOP_LOSS", "固定止损", false, "sxb.exit.plan.mode.STOP_LOSS", actions),
            formAction(
                "exit-plan-mode-TRAILING_STOP",
                "移动止损",
                trailing,
                "sxb.exit.plan.mode.TRAILING_STOP",
                actions)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            formAction(
                "exit-plan-basis-percent",
                "盈亏 %",
                true,
                "sxb.exit.plan.basis.RETURN_PERCENT",
                actions),
            formAction(
                "exit-plan-basis-price",
                "绝对价格",
                false,
                "sxb.exit.plan.basis.ABSOLUTE_PRICE",
                actions)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "exit-plan-percent-input",
                    "10",
                    "10",
                    TextInputStateV1.ModeV1.POSITIVE_DECIMAL,
                    true,
                    inputListener("sxb.exit.plan.percent.input", actions),
                    null),
                1f,
                90),
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "exit-plan-price-input",
                    "0.00",
                    "0.00",
                    TextInputStateV1.ModeV1.POSITIVE_DECIMAL,
                    true,
                    inputListener("sxb.exit.plan.price.input", actions),
                    null),
                1f,
                90)));
    if (trailing) {
      blocks.add(
          TradingFormContentV1.row(
              28,
              5,
              TradingFormContentV1.textCell(
                  TradingFormContentV1.TextRoleV1.CAPTION,
                  TradingFormContentV1.ToneV1.MUTED,
                  "回撤幅度",
                  0.7f,
                  56,
                  UiTextAlignment.LEFT),
              formAction(
                  "exit-plan-distance-200", "2%", false, "sxb.exit.plan.distance.200", actions),
              formAction(
                  "exit-plan-distance-500", "5%", true, "sxb.exit.plan.distance.500", actions),
              formAction(
                  "exit-plan-distance-1000",
                  "10%",
                  false,
                  "sxb.exit.plan.distance.1000",
                  actions)));
    } else {
      blocks.add(
          TradingFormContentV1.row(
              28,
              4,
              TradingFormContentV1.textCell(
                  TradingFormContentV1.TextRoleV1.CAPTION,
                  TradingFormContentV1.ToneV1.MUTED,
                  "快捷幅度",
                  0.7f,
                  56,
                  UiTextAlignment.LEFT),
              formAction(
                  "exit-plan-percent-preset-500",
                  "5%",
                  false,
                  "sxb.exit.plan.percent.preset.500",
                  actions),
              formAction(
                  "exit-plan-percent-preset-1000",
                  "10%",
                  true,
                  "sxb.exit.plan.percent.preset.1000",
                  actions),
              formAction(
                  "exit-plan-percent-preset-2000",
                  "20%",
                  false,
                  "sxb.exit.plan.percent.preset.2000",
                  actions),
              formAction(
                  "exit-plan-percent-preset-5000",
                  "50%",
                  false,
                  "sxb.exit.plan.percent.preset.5000",
                  actions)));
    }
    blocks.add(
        TradingFormContentV1.row(
            28,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    "退出比例",
                    0.72f,
                    62,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_WIDE_LABEL_WIDTH),
            formAction("exit-plan-ratio-25", "25%", false, "sxb.exit.plan.ratio.25", actions),
            formAction("exit-plan-ratio-50", "50%", true, "sxb.exit.plan.ratio.50", actions),
            formAction("exit-plan-ratio-75", "75%", false, "sxb.exit.plan.ratio.75", actions),
            formAction("exit-plan-ratio-100", "全部", false, "sxb.exit.plan.ratio.100", actions),
            formAction(
                "exit-plan-quantity-edit", "自定义", false, "sxb.exit.plan.quantity.edit", actions)));
    blocks.add(
        TradingFormContentV1.row(
            28,
            4,
            formAction("exit-plan-tif-day", "DAY", false, "sxb.exit.plan.tif.day", actions),
            formAction("exit-plan-tif-gtc", "GTC", true, "sxb.exit.plan.tif.gtc", actions)));
    blocks.add(
        TradingFormContentV1.row(
            32,
            5,
            formAction("exit-plan-cancel", "取消", false, "sxb.exit.plan.cancel", actions),
            formAction("exit-plan-apply", "创建自动退出计划", true, "sxb.exit.plan.apply", actions)));
    return new TradingFormContentV1(blocks);
  }

  private static NumericInputModalV1.Content numericInputContent(ActionPortV1 actions) {
    return new NumericInputModalV1.Content(
        "输入订单数量",
        "100",
        TextInputStateV1.ModeV1.POSITIVE_INTEGER,
        "请输入正整数数量。",
        "Enter 确认 · Esc 取消",
        "清零",
        "取消",
        "确认",
        value -> actions.press("numeric.input.change"),
        value -> actions.press("numeric.input.confirm"),
        () -> actions.press("numeric.input.cancel"));
  }

  private static TradingFormContentV1 companyMigrationContent(ActionPortV1 actions) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(formText("公司身份迁移"));
    blocks.add(formText("核对后写入新存档代次；现金、持仓、订单和历史保持同一映射。"));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            formAction(
                "company-migration-confirm",
                "确认迁移",
                true,
                "sxb.company.migration.confirm",
                actions),
            formAction(
                "company-migration-refresh",
                "重新检查",
                true,
                "sxb.company.migration.refresh",
                actions)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            formAction(
                "company-migration-cancel", "稍后处理", true, "sxb.company.migration.close", actions),
            formAction(
                "company-migration-close", "关闭", true, "sxb.company.migration.close", actions),
            formAction(
                "company-migration-continue",
                "继续",
                false,
                "sxb.company.migration.close",
                actions)));
    return new TradingFormContentV1(blocks);
  }

  /** 生产场景订单主页样本；所有动作 ID 与 Presenter 路由一致，供数据链与视口证据复用。 */
  private static OrdersDashboardContentV1 ordersDashboardContent(ActionPortV1 actions) {
    List<OrdersDashboardContentV1.ActionV1> tabs =
        Arrays.asList(
            ordersDashboardAction(
                "orders-tab-active",
                "活动",
                true,
                true,
                OrdersDashboardContentV1.ToneV1.MUTED,
                "sxb.orders.history.toggle",
                actions),
            ordersDashboardAction(
                "orders-tab-history",
                "历史",
                true,
                false,
                OrdersDashboardContentV1.ToneV1.MUTED,
                "sxb.orders.history.toggle",
                actions));
    List<OrdersDashboardContentV1.ActionV1> filters =
        Arrays.asList(
            ordersDashboardAction(
                "orders-filter-all",
                "全部 7",
                true,
                true,
                OrdersDashboardContentV1.ToneV1.ACCENT,
                "sxb.orders.filter.all",
                actions),
            ordersDashboardAction(
                "orders-filter-cancellable",
                "可撤 5",
                true,
                false,
                OrdersDashboardContentV1.ToneV1.MUTED,
                "sxb.orders.filter.cancellable",
                actions),
            ordersDashboardAction(
                "orders-filter-batched",
                "分批 4",
                true,
                false,
                OrdersDashboardContentV1.ToneV1.MUTED,
                "sxb.orders.filter.batched",
                actions));
    OrdersDashboardContentV1.SearchV1 search =
        new OrdersDashboardContentV1.SearchV1(
            "orders-search",
            "",
            "搜索公司 / 类型",
            true,
            false,
            new OrdersDashboardContentV1.SearchListenerV1() {
              @Override
              public void changed(String value) {
                actions.press("sxb.orders.search.apply");
              }

              @Override
              public void submitted(String value) {
                actions.press("sxb.orders.search.apply");
              }

              @Override
              public void cancelled() {
                actions.press("sxb.orders.search.apply");
              }
            });
    List<OrdersDashboardContentV1.OrderCardV1> cards =
        Arrays.asList(
            new OrdersDashboardContentV1.OrderCardV1(
                "order-1",
                "买入",
                OrdersDashboardContentV1.ToneV1.POSITIVE,
                "天工集团",
                org.sectorbourse.ui.TradingWorkstationPaletteV1.ACCENT,
                "限价",
                "40 / 100",
                "91.20",
                "活动中",
                OrdersDashboardContentV1.ToneV1.ACCENT,
                0.4f,
                OrdersDashboardContentV1.ToneV1.POSITIVE,
                "分批",
                "冻结 3.65K",
                true,
                new OrdersDashboardContentV1.TooltipV1(
                    "天工集团 · 限价买入", "40 / 100 股", "价格 91.20 · GTC", "冻结 3.65K", "剩余 60 股"),
                () -> actions.press("sxb.order.select:order-1")),
            new OrdersDashboardContentV1.OrderCardV1(
                "order-2",
                "卖出",
                OrdersDashboardContentV1.ToneV1.NEGATIVE,
                "哈尔登民生集团",
                PlayerFactionColorPresetV1.PURPLE.argb(),
                "止损",
                "25 / 25",
                "74.80",
                "待触发",
                OrdersDashboardContentV1.ToneV1.WARNING,
                1f,
                OrdersDashboardContentV1.ToneV1.NEGATIVE,
                "基础止损",
                "预计 1.87K",
                false,
                new OrdersDashboardContentV1.TooltipV1(
                    "哈尔登民生集团 · 止损卖出", "25 / 25 股", "触发 74.80", "预计 1.87K", "剩余 0 股"),
                () -> actions.press("sxb.order.select:order-2")));
    OrdersDashboardContentV1.ExecutionV1 execution =
        new OrdersDashboardContentV1.ExecutionV1(
            "分批执行",
            "天工集团 · 剩余 60 / 100 股",
            "今日上限 20 股",
            Arrays.asList(
                new OrdersDashboardContentV1.TimelinePointV1(
                    "03-24", "已成交 20", OrdersDashboardContentV1.ToneV1.SUCCESS),
                new OrdersDashboardContentV1.TimelinePointV1(
                    "03-25", "已成交 20", OrdersDashboardContentV1.ToneV1.SUCCESS),
                new OrdersDashboardContentV1.TimelinePointV1(
                    "03-26", "今日 20", OrdersDashboardContentV1.ToneV1.ACCENT),
                new OrdersDashboardContentV1.TimelinePointV1(
                    "03-27", "待执行 20", OrdersDashboardContentV1.ToneV1.WARNING)),
            0.4f,
            "已执行 40%");
    return new OrdersDashboardContentV1(
        false,
        Arrays.asList(
            new OrdersDashboardContentV1.MetricV1(
                "活动委托", "7 笔", "可撤 5 笔", OrdersDashboardContentV1.ToneV1.TEXT),
            new OrdersDashboardContentV1.MetricV1(
                "冻结资金", "12.45K cr", "订单预占", OrdersDashboardContentV1.ToneV1.TEXT),
            new OrdersDashboardContentV1.MetricV1(
                "今日成交", "4 笔", "成交额 8.64K", OrdersDashboardContentV1.ToneV1.TEXT),
            new OrdersDashboardContentV1.MetricV1(
                "需要关注", "1 笔", "价格触发", OrdersDashboardContentV1.ToneV1.WARNING)),
        tabs,
        filters,
        search,
        ordersDashboardAction(
            "orders-sort-recent",
            "最近",
            true,
            false,
            OrdersDashboardContentV1.ToneV1.MUTED,
            "sxb.orders.sort.recent",
            actions),
        "活动委托",
        "2",
        "悬停查看详情",
        cards,
        execution,
        "没有符合当前筛选的活动委托。");
  }

  private static OrdersInspectorContentV1 ordersInspectorContent(ActionPortV1 actions) {
    OrdersInspectorContentV1.DetailsV1 details =
        new OrdersInspectorContentV1.DetailsV1(
            "委托详情",
            "活动中",
            OrdersDashboardContentV1.ToneV1.ACCENT,
            "天工集团",
            org.sectorbourse.ui.TradingWorkstationPaletteV1.ACCENT,
            "买入",
            OrdersDashboardContentV1.ToneV1.POSITIVE,
            "限价",
            "40 / 100 已成交",
            "60 剩余",
            0.4f,
            Arrays.asList(
                new OrdersInspectorContentV1.KeyValueV1(
                    "委托价", "91.20", OrdersDashboardContentV1.ToneV1.TEXT),
                new OrdersInspectorContentV1.KeyValueV1(
                    "有效期", "GTC", OrdersDashboardContentV1.ToneV1.TEXT),
                new OrdersInspectorContentV1.KeyValueV1(
                    "冻结", "3.65K cr", OrdersDashboardContentV1.ToneV1.TEXT),
                new OrdersInspectorContentV1.KeyValueV1(
                    "预计费用", "1.82 cr", OrdersDashboardContentV1.ToneV1.TEXT),
                new OrdersInspectorContentV1.KeyValueV1(
                    "委托数量", "100 股", OrdersDashboardContentV1.ToneV1.TEXT),
                new OrdersInspectorContentV1.KeyValueV1(
                    "剩余数量", "60 股", OrdersDashboardContentV1.ToneV1.TEXT)));
    OrdersInspectorContentV1.PricePathV1 path =
        new OrdersInspectorContentV1.PricePathV1(
            "价格路径",
            "限价 91.20",
            Arrays.asList(84.8f, 86.1f, 87.2f, 88.4f, 89.6f),
            91.2f,
            true,
            "现价",
            "89.60",
            "距委托价 -1.60");
    OrdersInspectorContentV1.ConstraintsV1 constraints =
        new OrdersInspectorContentV1.ConstraintsV1(
            "执行约束",
            Arrays.asList(
                new OrdersInspectorContentV1.KeyValueV1(
                    "可用保证金", "124.00K cr", OrdersDashboardContentV1.ToneV1.TEXT),
                new OrdersInspectorContentV1.KeyValueV1(
                    "今日剩余额度", "20 股", OrdersDashboardContentV1.ToneV1.TEXT),
                new OrdersInspectorContentV1.KeyValueV1(
                    "风险检查", "通过", OrdersDashboardContentV1.ToneV1.SUCCESS),
                new OrdersInspectorContentV1.KeyValueV1(
                    "冻结资金", "3.65K cr", OrdersDashboardContentV1.ToneV1.TEXT),
                new OrdersInspectorContentV1.KeyValueV1(
                    "预计费用", "1.82 cr", OrdersDashboardContentV1.ToneV1.TEXT)),
            3);
    OrdersInspectorContentV1.SlicesV1 slices =
        new OrdersInspectorContentV1.SlicesV1(
            "切片记录",
            Arrays.asList(
                new OrdersInspectorContentV1.SliceRowV1(
                    "03-25", "20 股", "91.18", "已成交", OrdersDashboardContentV1.ToneV1.SUCCESS),
                new OrdersInspectorContentV1.SliceRowV1(
                    "03-24", "20 股", "91.20", "已成交", OrdersDashboardContentV1.ToneV1.SUCCESS)));
    OrdersInspectorContentV1.ActionsV1 actionList =
        new OrdersInspectorContentV1.ActionsV1(
            ordersDashboardAction(
                "cancel-selected-order",
                "撤单",
                true,
                false,
                OrdersDashboardContentV1.ToneV1.NEGATIVE,
                "sxb.cancel:order-1",
                actions),
            ordersDashboardAction(
                "view-selected-order-company",
                "查看公司",
                true,
                false,
                OrdersDashboardContentV1.ToneV1.ACCENT,
                "sxb.orders.view_company:order-1",
                actions));
    return new OrdersInspectorContentV1(
        false, details, path, constraints, slices, actionList, "选择一笔活动委托查看详情。");
  }

  private static OrdersDashboardContentV1.ActionV1 ordersDashboardAction(
      String id,
      String label,
      boolean enabled,
      boolean selected,
      OrdersDashboardContentV1.ToneV1 tone,
      String actionId,
      ActionPortV1 actions) {
    return new OrdersDashboardContentV1.ActionV1(
        id, label, enabled, selected, tone, () -> actions.press(actionId));
  }

  private static ReadOnlyDataContentV1 marketInspectorContent(ActionPortV1 actions) {
    List<ReadOnlyDataContentV1.ActionV1> list =
        Arrays.asList(
            readOnlyAction(
                "market-enter-trade",
                "进入交易",
                true,
                false,
                "sxb.select-market:instrument-0",
                actions),
            readOnlyAction(
                "market-watchlist", "加入自选", true, false, "sxb.watchlist.toggle", actions));
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION, ReadOnlyDataContentV1.ToneV1.MUTED, "市场信息"));
    blocks.add(
        ReadOnlyDataContentV1.highlightedText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.FOCUS,
            "科尔文材料集团 1367.70 +1.80%",
            "科尔文材料集团",
            PlayerFactionColorPresetV1.PURPLE.argb()));
    blocks.add(ReadOnlyDataContentV1.actionList("", list));
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  private static ReadOnlyDataContentV1 accountPageContent(ActionPortV1 actions) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION, ReadOnlyDataContentV1.ToneV1.MUTED, "持仓"));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.POSITIVE,
            "浮动盈亏 +15.75K cr (+3.93%)"));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "风险与保证金"));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.SUCCESS,
            "健康 保证金比例 184.2% 保证金权益 1.24M cr 可用保证金 612.40K cr"));
    blocks.add(
        ReadOnlyDataContentV1.highlightedText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "账本流水 206-03-14 成交 +3.65K cr 科尔文材料集团 x40",
            "科尔文材料集团",
            PlayerFactionColorPresetV1.PURPLE.argb()));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "风险事件 当前风险 健康 市场恢复 订单活动"));
    return new ReadOnlyDataContentV1(
        Arrays.asList("账本流水", "成交", "风险事件"),
        0,
        index -> actions.press("sxb.account.activity:" + index),
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        new ReadOnlyDataContentV1.PagerV1(
            "页 1/2",
            "<",
            ">",
            false,
            true,
            () -> actions.press("sxb.account.activity.page.previous"),
            () -> actions.press("sxb.account.activity.page.next")));
  }

  /**
   * 构造生产月历页的完整 retained 样板，确保日期格与其动作契约进入自动 inventory。
   *
   * <p>月历不是只在运行时临时出现的分支：清单门禁必须构造并布局同一套日期按钮，否则漏绑定或未来 新增控件语法会绕过静态检查，直到玩家切换页签才暴露。
   */
  private static ReadOnlyDataContentV1 accountCalendarPageContent(ActionPortV1 actions) {
    List<ReadOnlyDataContentV1.ActionV1> toolbar =
        Arrays.asList(
            readOnlyAction(
                "account-calendar-previous",
                "<",
                true,
                false,
                "sxb.account.calendar.previous",
                actions),
            readOnlyAction(
                "account-calendar-next", ">", true, false, "sxb.account.calendar.next", actions));
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "206 年 3 月"));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "206-03-14  已实现 +2.4K  股息 +0  费用 -120  净额 +2.28K  事件 3"));
    List<ReadOnlyDataContentV1.CalendarDayV1> days =
        new ArrayList<ReadOnlyDataContentV1.CalendarDayV1>(30);
    long gameDayBase = 206L * 360L + 2L * 30L;
    for (int day = 1; day <= 30; day++) {
      ReadOnlyDataContentV1.ToneV1 tone =
          day % 5 == 0
              ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
              : day % 3 == 0
                  ? ReadOnlyDataContentV1.ToneV1.TEXT
                  : ReadOnlyDataContentV1.ToneV1.POSITIVE;
      String amount = day % 5 == 0 ? "-820" : day % 3 == 0 ? "0" : "+1.2K";
      long gameDay = gameDayBase + day - 1L;
      days.add(
          new ReadOnlyDataContentV1.CalendarDayV1(
              day,
              String.format(java.util.Locale.ROOT, "%02d\n%s", day, amount),
              tone,
              day <= 14,
              day == 14,
              () -> actions.press("sxb.account.calendar.day:" + gameDay)));
    }
    blocks.add(ReadOnlyDataContentV1.calendar("", days));
    String[] activityIds = {"ledger", "calendar", "fills", "risk"};
    return new ReadOnlyDataContentV1(
        Arrays.asList("账本流水", "日历", "成交", "风险事件"),
        1,
        index -> actions.press("sxb.account.activity:" + activityIds[index]),
        toolbar,
        blocks,
        null);
  }

  /** 构造生产观景台控制面板样板，让全部设置控件与透明大开口进入自动 inventory。 */
  private static PortholeDeckContentV1 portholeDeckContent(ActionPortV1 actions) {
    org.sectorbourse.ui.PortholeVisualSettingsV1 settings =
        org.sectorbourse.ui.PortholeVisualSettingsV1.defaults();
    List<PortholeDeckContentV1.TintV1> tints =
        Arrays.asList(
            new PortholeDeckContentV1.TintV1(
                "cool_white",
                "冷白",
                "选中",
                "预设",
                org.sectorbourse.ui.PortholeVisualSettingsV1.GlassTintV1.COOL_WHITE.rgb(),
                true,
                () -> actions.press("sxb.porthole.glass_tint:cool_white")),
            new PortholeDeckContentV1.TintV1(
                "warm_gold",
                "暖金",
                "选中",
                "预设",
                org.sectorbourse.ui.PortholeVisualSettingsV1.GlassTintV1.WARM_GOLD.rgb(),
                false,
                () -> actions.press("sxb.porthole.glass_tint:warm_gold")),
            new PortholeDeckContentV1.TintV1(
                "indigo",
                "靛蓝",
                "选中",
                "预设",
                org.sectorbourse.ui.PortholeVisualSettingsV1.GlassTintV1.INDIGO.rgb(),
                false,
                () -> actions.press("sxb.porthole.glass_tint:indigo")));
    return new PortholeDeckContentV1(
        settings,
        "观景控制",
        "舷窗模式",
        Arrays.asList(
            new PortholeDeckContentV1.SliderV1(
                "glass-reflection",
                "玻璃反光",
                settings.glassReflectionPercent(),
                (value, committed) -> actions.press("sxb.porthole.glass_reflection")),
            new PortholeDeckContentV1.SliderV1(
                "flow-speed",
                "流光速度",
                settings.flowSpeedPercent(),
                (value, committed) -> actions.press("sxb.porthole.flow_speed"))),
        Arrays.asList(
            new PortholeDeckContentV1.ToggleV1(
                "dynamic-light",
                "动态光影",
                settings.dynamicLight(),
                () -> actions.press("sxb.porthole.dynamic_light")),
            new PortholeDeckContentV1.ToggleV1(
                "frame-highlight",
                "窗框高光",
                settings.frameHighlight(),
                () -> actions.press("sxb.porthole.frame_highlight"))),
        "环境",
        Arrays.asList(
            new PortholeDeckContentV1.InfoRowV1("星系", "玛雅苏拉"),
            new PortholeDeckContentV1.InfoRowV1("停泊点", "深锚站"),
            new PortholeDeckContentV1.InfoRowV1("市场状态", "本地市场正常交易"),
            new PortholeDeckContentV1.InfoRowV1("环境光", "冷白")),
        "玻璃色调",
        tints,
        Arrays.asList(
            new PortholeDeckContentV1.StatusItemV1("当前星系", "玛雅苏拉"),
            new PortholeDeckContentV1.StatusItemV1("本地市场", "深锚站"),
            new PortholeDeckContentV1.StatusItemV1("游戏时间", "206-03-26 12:21")),
        "返回交易终端",
        () -> actions.press("sxb.workspace:instrument"));
  }

  private static TradingFormContentV1 accountTicketContent(ActionPortV1 actions) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(formText("账户 · 现金 824.20K cr"));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "wallet-deposit-input",
                    "1000",
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    true,
                    inputListener("sxb.wallet.deposit.input", actions),
                    null),
                2.2f,
                72),
            formAction("wallet-deposit-submit", "存入", true, "sxb.wallet.deposit.inline", actions)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "wallet-withdraw-input",
                    "1000",
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    true,
                    inputListener("sxb.wallet.withdraw.input", actions),
                    null),
                2.2f,
                72),
            formAction(
                "wallet-withdraw-submit", "取出", true, "sxb.wallet.withdraw.inline", actions)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            formAction(
                "wallet-deposit-preset", "存入 1,000", true, "sxb.wallet.deposit.1000", actions),
            formAction(
                "wallet-withdraw-preset", "取出 1,000", true, "sxb.wallet.withdraw.1000", actions)));
    return new TradingFormContentV1(blocks);
  }

  private static CompanyResearchContentV1 companyResearchContent() {
    List<CompanyResearchContentV1.NewsCardV1> cards =
        Arrays.asList(
            new CompanyResearchContentV1.NewsCardV1(
                "company-news-sample-1",
                "206-03-26",
                "经营报告",
                CompanyResearchContentV1.NewsCategoryV1.CORPORATE,
                "科尔文材料集团第一季度经营快报：盈利",
                "覆盖 6 个市场，数据覆盖率 92.4%；经营收入与产能利用率同步改善。",
                "覆盖 6 个市场，数据覆盖率 92.4%；经营收入与产能利用率同步改善。\n\n"
                    + "本报告为未审计的当前投影快照，后续仍需结合成交、产能和现金流数据继续核验。",
                "2026 年第一季度",
                "盈利",
                CompanyResearchContentV1.ToneV1.POSITIVE,
                Arrays.asList(
                    new CompanyResearchContentV1.NewsHighlightV1(
                        "科尔文材料集团", PlayerFactionColorPresetV1.PURPLE.argb()),
                    new CompanyResearchContentV1.NewsHighlightV1(
                        "盈利", CompanyResearchContentV1.ToneV1.POSITIVE)),
                IGNORE_CALLBACK),
            new CompanyResearchContentV1.NewsCardV1(
                "company-news-sample-2",
                "206-03-24",
                "风险",
                CompanyResearchContentV1.NewsCategoryV1.RISK,
                "红条誓言者集结舰队，目标指向阿克斯尼亚",
                "远征进入准备阶段，目标市场及其产业链公司风险敞口上升。",
                "远征进入准备阶段，目标市场及其产业链公司风险敞口上升。\n\n" + "行动仍可能被防御力量或谈判中止。",
                "阿克斯尼亚",
                "偏空 -0.0108%",
                CompanyResearchContentV1.ToneV1.NEGATIVE,
                Collections.<CompanyResearchContentV1.NewsHighlightV1>emptyList(),
                IGNORE_CALLBACK));
    List<CompanyResearchContentV1.NewsFilterV1> filters =
        Arrays.asList(
            new CompanyResearchContentV1.NewsFilterV1("all", "全部", true, true, IGNORE_CALLBACK),
            new CompanyResearchContentV1.NewsFilterV1(
                "operations", "经营", false, true, IGNORE_CALLBACK),
            new CompanyResearchContentV1.NewsFilterV1("risk", "风险", false, true, IGNORE_CALLBACK),
            new CompanyResearchContentV1.NewsFilterV1(
                "corporate", "公司行动", false, true, IGNORE_CALLBACK));
    List<CompanyResearchContentV1.BlockV1> blocks =
        Collections.<CompanyResearchContentV1.BlockV1>singletonList(
            CompanyResearchContentV1.newsBoard("公司资讯", filters, "本月", cards, "当前分类没有可显示的资讯。"));
    return new CompanyResearchContentV1(
        Arrays.asList("概览", "经营资产", "财务", "股东股本", "资讯"),
        4,
        blocks,
        new CompanyResearchContentV1.PagerV1(
            "页 1/2", "<", ">", false, true, IGNORE_CALLBACK, IGNORE_CALLBACK));
  }

  private static CompanyInspectorContentV1 companyInspectorContent(ActionPortV1 actions) {
    CompanyInspectorContentV1.QuoteV1 quote =
        new CompanyInspectorContentV1.QuoteV1(
            "交易快照",
            "可交易",
            CompanyResearchContentV1.ToneV1.POSITIVE,
            "1,367.70",
            "+0.09%",
            CompanyResearchContentV1.ToneV1.POSITIVE,
            Arrays.asList(
                new CompanyInspectorContentV1.KeyValueV1("买价", "1,367.10"),
                new CompanyInspectorContentV1.KeyValueV1("卖价", "1,368.30"),
                new CompanyInspectorContentV1.KeyValueV1("价差", "1.20"),
                new CompanyInspectorContentV1.KeyValueV1("市场时点", "12:21")),
            "进入交易",
            true,
            () -> actions.press("sxb.workspace:instrument"));
    CompanyInspectorContentV1.HoldingV1 holding =
        new CompanyInspectorContentV1.HoldingV1(
            "我的持仓",
            "120 股",
            0.18f,
            Arrays.asList(
                new CompanyInspectorContentV1.KeyValueV1("成本", "1,260.00"),
                new CompanyInspectorContentV1.KeyValueV1("市值", "164.12K"),
                new CompanyInspectorContentV1.KeyValueV1("浮盈", "+12.92K"),
                new CompanyInspectorContentV1.KeyValueV1("月股息", "184.00")),
            "占总股本 0.0012%");
    CompanyInspectorContentV1.StatusV1 status =
        new CompanyInspectorContentV1.StatusV1(
            "公司状态",
            "正常上市",
            CompanyResearchContentV1.ToneV1.POSITIVE,
            Arrays.asList(
                new CompanyInspectorContentV1.KeyValueV1("生命周期", "活跃"),
                new CompanyInspectorContentV1.KeyValueV1("总股本", "10.00M 股"),
                new CompanyInspectorContentV1.KeyValueV1("上市日期", "206-03-22"),
                new CompanyInspectorContentV1.KeyValueV1("覆盖市场", "6"),
                new CompanyInspectorContentV1.KeyValueV1("观察窗口", "12")),
            "数据覆盖",
            "92.4%",
            0.924f,
            Arrays.asList(
                new CompanyInspectorContentV1.CoverageRowV1(
                    "经营数据", "96%", 0.96f, CompanyResearchContentV1.ToneV1.INFO),
                new CompanyInspectorContentV1.CoverageRowV1(
                    "商品价格", "91%", 0.91f, CompanyResearchContentV1.ToneV1.INFO),
                new CompanyInspectorContentV1.CoverageRowV1(
                    "风险事件", "88%", 0.88f, CompanyResearchContentV1.ToneV1.INFO),
                new CompanyInspectorContentV1.CoverageRowV1(
                    "市场覆盖", "94%", 0.94f, CompanyResearchContentV1.ToneV1.INFO)),
            "查看全部公告",
            true,
            () -> actions.press("company.research.tab"));
    return new CompanyInspectorContentV1(quote, holding, status);
  }

  private static ReadOnlyDataContentV1 diagnosticsPageContent() {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION, ReadOnlyDataContentV1.ToneV1.MUTED, "运行状态"));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "会话 00000041 日 240 市场点 0"));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "持久化与市场健康"));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.SUCCESS,
            "允许写入 可写 映射稳定 上市 51 停牌 27 退市 4"));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "风险与订单事件"));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.WARNING,
            "市场点 240 风险 警告 风险预警"));
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  private static TradingFormContentV1 diagnosticsSideContent(ActionPortV1 actions) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(formText("诊断操作"));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            formAction("sxb.diagnostic.export", "导出诊断", true, "sxb.diagnostic.export", actions),
            formAction(
                "sxb.company.migration.review",
                "迁移复核",
                true,
                "sxb.company.migration.review",
                actions)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            formAction("sxb.test:scenario-1", "铺量场景 1", true, "sxb.test:scenario-1", actions)));
    return new TradingFormContentV1(blocks);
  }

  private static UiNode watchlistToggleView(
      TradingWorkstationLayoutV1.Bounds bounds, ActionPortV1 actions) {
    int width = sizeWidth(bounds);
    int height = sizeHeight(bounds);
    return new WatchlistToggleViewV1(
        width,
        height,
        Arrays.asList(
            new WatchlistToggleViewV1.Item(
                "instrument-0",
                6,
                100,
                20,
                28,
                GlyphButton.Kind.MINUS,
                UiTheme.defaults().colors().info(),
                true,
                () -> actions.press("sxb.watchlist.toggle:instrument-0")),
            new WatchlistToggleViewV1.Item(
                "instrument-1",
                6,
                144,
                20,
                28,
                GlyphButton.Kind.PLUS,
                UiTheme.defaults().colors().mutedText(),
                true,
                () -> actions.press("sxb.watchlist.toggle:instrument-1"))));
  }

  private static TradingFormContentV1.CellV1 formAction(
      String id, String label, boolean selected, String route, ActionPortV1 actions) {
    return TradingFormContentV1.buttonCell(
        new TradingFormContentV1.ActionV1(
            id,
            label,
            true,
            selected,
            selected ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
            () -> actions.press(route)),
        1f,
        72);
  }

  private static TradingFormContentV1.TextInputListenerV1 inputListener(
      String actionId, ActionPortV1 actions) {
    return new TradingFormContentV1.TextInputListenerV1() {
      @Override
      public void changed(String value) {
        actions.press(actionId);
      }

      @Override
      public void submitted(String value) {
        actions.press(actionId);
      }

      @Override
      public void cancelled() {
        actions.press(actionId);
      }
    };
  }

  /** 生产场景的仓位表标签列与运行时共享同一固定宽度。 */
  private static TradingFormContentV1.CellV1 positionTableLabel(String text) {
    return TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            text,
            1f,
            POSITION_TABLE_LABEL_WIDTH,
            UiTextAlignment.LEFT)
        .withFixedWidth(POSITION_TABLE_LABEL_WIDTH);
  }

  /** 生产场景构造一行四列键值表，保证与真实 Presenter 的列结构一致。 */
  private static TradingFormContentV1.BlockV1 positionTableRow(
      String leftLabel,
      String leftValue,
      TradingFormContentV1.ToneV1 leftTone,
      String rightLabel,
      String rightValue,
      TradingFormContentV1.ToneV1 rightTone) {
    return TradingFormContentV1.row(
        20,
        6,
        positionTableLabel(leftLabel),
        TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.BODY,
            leftTone,
            leftValue,
            1f,
            48,
            UiTextAlignment.RIGHT),
        positionTableLabel(rightLabel),
        TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.BODY,
            rightTone,
            rightValue,
            1f,
            48,
            UiTextAlignment.RIGHT));
  }

  private static TradingFormContentV1.TextBlockV1 formText(String text) {
    return TradingFormContentV1.text(
        TradingFormContentV1.TextRoleV1.BODY, TradingFormContentV1.ToneV1.TEXT, text);
  }

  private static ReadOnlyDataContentV1.ActionV1 readOnlyAction(
      String id,
      String label,
      boolean enabled,
      boolean selected,
      String route,
      ActionPortV1 actions) {
    return new ReadOnlyDataContentV1.ActionV1(
        id, label, enabled, selected, () -> actions.press(route));
  }

  private static int sizeWidth(TradingWorkstationLayoutV1.Bounds bounds) {
    return Math.max(1, Math.round(bounds.width()));
  }

  private static int sizeHeight(TradingWorkstationLayoutV1.Bounds bounds) {
    return Math.max(1, Math.round(bounds.height()));
  }
}
