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
import java.util.function.Function;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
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
            marketRailContent(shell.marketWatch(), actions)));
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
            sizeWidth(shell.chart()),
            sizeHeight(shell.chart()),
            PriceChartFixtureContentV1.create(actions::press)));
    addSurface(
        surfaces,
        "trading.ticket",
        "trading",
        shell.ticket(),
        new TradingTicketViewV1(
            sizeWidth(shell.ticket()),
            sizeHeight(shell.ticket()),
            tradingTicketContent(shell.ticket(), actions)));
    addSurface(
        surfaces,
        "market.screener.list",
        "markets",
        shell.chart(),
        new MarketScreenerViewV1(
            sizeWidth(shell.chart()),
            sizeHeight(shell.chart()),
            MarketScreenerFixtureContentV1.create(
                MarketScreenerFixtureContentV1.ModeV1.LIST,
                sizeHeight(shell.chart()),
                actions::press)));
    addSurface(
        surfaces,
        "market.screener.heatmap",
        "markets",
        shell.chart(),
        new MarketScreenerViewV1(
            sizeWidth(shell.chart()),
            sizeHeight(shell.chart()),
            MarketScreenerFixtureContentV1.create(
                MarketScreenerFixtureContentV1.ModeV1.SECTOR_HEATMAP,
                sizeHeight(shell.chart()),
                actions::press)));
    addSurface(
        surfaces,
        "market.screener.company-heatmap",
        "markets",
        shell.chart(),
        new MarketScreenerViewV1(
            sizeWidth(shell.chart()),
            sizeHeight(shell.chart()),
            MarketScreenerFixtureContentV1.create(
                MarketScreenerFixtureContentV1.ModeV1.COMPANY_HEATMAP,
                sizeHeight(shell.chart()),
                actions::press)));
    addSurface(
        surfaces,
        "market.inspector",
        "markets",
        shell.ticket(),
        new ReadOnlyDataViewV1(
            sizeWidth(shell.ticket()),
            sizeHeight(shell.ticket()),
            MarketScreenerFixtureContentV1.inspectorContent(actions::press)));
    addSurface(
        surfaces,
        "orders.page",
        "orders",
        shell.chart(),
        new OrdersDashboardViewV1(
            sizeWidth(shell.chart()),
            sizeHeight(shell.chart()),
            OrdersFixtureContentV1.dashboard(false)));
    addSurface(
        surfaces,
        "orders.side",
        "orders",
        shell.ticket(),
        new OrdersInspectorViewV1(
            sizeWidth(shell.ticket()),
            sizeHeight(shell.ticket()),
            OrdersFixtureContentV1.inspector(false)));
    addSurface(
        surfaces,
        "account.page",
        "account",
        shell.chart(),
        new AccountDashboardViewV1(
            sizeWidth(shell.chart()),
            sizeHeight(shell.chart()),
            AccountFixtureContentV1.dashboard(AccountActivityModeV1.LEDGER)));
    addSurface(
        surfaces,
        "account.calendar.page",
        "account",
        shell.chart(),
        new AccountCalendarViewV1(
            sizeWidth(shell.chart()),
            sizeHeight(shell.chart()),
            AccountFixtureContentV1.calendar(false, false)));
    addSurface(
        surfaces,
        "account.calendar.inspector",
        "account",
        shell.ticket(),
        new AccountCalendarInspectorViewV1(
            sizeWidth(shell.ticket()),
            sizeHeight(shell.ticket()),
            AccountFixtureContentV1.calendarInspector(false, false)));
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
        new AccountInspectorViewV1(
            sizeWidth(shell.ticket()),
            sizeHeight(shell.ticket()),
            AccountFixtureContentV1.walletInspector()));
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
                TradingFormFixtureContentV1.exitPlan(true, Function.identity(), actions::press),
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
                TradingFormFixtureContentV1.exitPlan(false, Function.identity(), actions::press),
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
                TradingFormFixtureContentV1.numericInputDeposit(
                    Function.identity(), actions::press))));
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
    MarketScreenerContentV1 sectorRanking =
        MarketScreenerFixtureContentV1.create(
            MarketScreenerFixtureContentV1.ModeV1.SECTOR_HEATMAP,
            Math.max(1, height),
            actions::press);
    MarketScreenerContentV1 companyRanking =
        MarketScreenerFixtureContentV1.create(
            MarketScreenerFixtureContentV1.ModeV1.COMPANY_HEATMAP,
            Math.max(1, height),
            actions::press);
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
                MarketRankingOverlayPanelV1.heightFor(height, sectorRanking.rows().size()),
                sectorRanking,
                "关闭",
                () -> actions.press("sxb.market.ranking.close"),
                () -> actions.press("sxb.market.ranking.close"))));
    addSurface(
        surfaces,
        "overlay.market-ranking-companies",
        "overlay",
        UiRect.viewport(width, height),
        overlayRoot(
            width,
            height,
            new MarketRankingOverlayPanelV1(
                MarketRankingOverlayPanelV1.widthFor(width),
                MarketRankingOverlayPanelV1.heightFor(height, companyRanking.rows().size()),
                companyRanking,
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

  private static MarketRailContentV1 marketRailContent(
      TradingWorkstationLayoutV1.Bounds bounds, ActionPortV1 actions) {
    return MarketRailFixtureContentV1.create(
        Math.max(1, Math.round(bounds.height())),
        false,
        true,
        true,
        "科尔文材料集团",
        Function.identity(),
        actions::press);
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
                PlayerFactionColorPresetV1.PURPLE.displayArgb(),
                () -> actions.press("sxb.select-market:instrument:0")),
            new CompanyRailContentV1.RowV1(
                "catalog:1",
                "晶格材料集团",
                "已暂停",
                CompanyRailContentV1.ToneV1.WARNING,
                false,
                PlayerFactionColorPresetV1.CYAN.displayArgb(),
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
    return ContextHeaderFixtureContentV1.trading(Function.identity(), actions::press);
  }

  private static ContextHeaderContentV1 companyContextHeaderContent(ActionPortV1 actions) {
    return ContextHeaderFixtureContentV1.company(false, Function.identity(), actions::press);
  }

  private static TradingTicketViewV1.Content tradingTicketContent(
      TradingWorkstationLayoutV1.Bounds bounds, ActionPortV1 actions) {
    // 证据场景使用融资限价分支覆盖杠杆滑杆、价格输入和真实动作出口；预览使用同一工厂的现金分支。
    return TradingFormFixtureContentV1.ticket(
        sizeWidth(bounds), sizeHeight(bounds), true, Function.identity(), actions::press);
  }

  private static TradingFormContentV1 companyMigrationContent(ActionPortV1 actions) {
    // 迁移弹窗的文案、禁用态与动作 ID 属于同一份共享夹具；证据场景只注入动作出口，
    // 不在本类继续维护第二套表单结构，离线预览也会直接消费同一对象。
    return CompanyMigrationFixtureContentV1.content(actions::press);
  }

  /** 构造生产观景台控制面板样板，让全部设置控件与透明大开口进入自动 inventory。 */
  private static PortholeDeckContentV1 portholeDeckContent(ActionPortV1 actions) {
    return PortholeDeckFixtureContentV1.create(text -> text, actions::press);
  }

  private static CompanyResearchContentV1 companyResearchContent() {
    // 证据场景与离线预览共用同一夹具，避免两处新闻卡、分页和栏目文案再次漂移。
    return CompanyResearchFixtureContentV1.content();
  }

  private static CompanyInspectorContentV1 companyInspectorContent(ActionPortV1 actions) {
    return CompanyInspectorFixtureContentV1.create(
        false, false, Function.identity(), actions::press);
  }

  private static ReadOnlyDataContentV1 diagnosticsPageContent() {
    return DiagnosticsFixtureContentV1.page(Function.identity());
  }

  private static TradingFormContentV1 diagnosticsSideContent(ActionPortV1 actions) {
    return DiagnosticsFixtureContentV1.side(Function.identity(), actions::press, true);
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

  private static int sizeWidth(TradingWorkstationLayoutV1.Bounds bounds) {
    return Math.max(1, Math.round(bounds.width()));
  }

  private static int sizeHeight(TradingWorkstationLayoutV1.Bounds bounds) {
    return Math.max(1, Math.round(bounds.height()));
  }
}
