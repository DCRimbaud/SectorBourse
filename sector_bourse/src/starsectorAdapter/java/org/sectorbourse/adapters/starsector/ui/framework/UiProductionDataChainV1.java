/*
 * 职责：把生产 retained 控件/动态字段在真实构造点绑定到数据链契约，并在清单构建作用域内自动登记。
 * 边界：只保存声明元数据，不读取业务状态；契约处理器必须解析为当前 retained 类型真实方法。
 * 失败语义：未知控件保持未绑定并交由 UiRoot 观察器上报 mismatch；构建作用域退出时一定清理线程局部值。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.sectorbourse.ui.UiDataChainBindingV1;
import org.sectorbourse.ui.UiDataChainCollectorV1;

/** 生产控件统一数据链绑定入口。 */
public final class UiProductionDataChainV1 {
  /** 公司势力/行业浮窗选项的共享绑定标识；输入宿主与 retained 控件只引用此常量。 */
  public static final String COMPANY_FILTER_OPTION_BINDING = "company-filter-options";

  /** 行情公司热力图的行业筛选浮窗选项绑定标识。 */
  public static final String MARKET_INDUSTRY_FILTER_OPTION_BINDING = "market-industry-options";

  private static final String PARSER_MARKET =
      "LiveRuntimeDomainTypedMappingV1.typedHostRuntimeSnapshotResult";
  private static final String PARSER_COMPANY =
      "LiveRuntimeDomainTypedMappingV1.typedCompanyProjection";
  private static final String PARSER_RISK = "LiveRuntimeDomainTypedMappingV1.typedRiskSnapshot";
  private static final String PARSER_ORDER = "LiveRuntimeDomainTypedMappingV1.typedOrderSnapshot";
  private static final String PARSER_TYPED =
      "LiveRuntimeDomainTypedMappingV1.typedHostRuntimeSnapshotResult";
  private static final String PARSER_COMMITTED =
      "LiveRuntimeDomainTypedMappingV1.typedHostRuntimeSnapshotResult";
  private static final String PARSER_HISTORY =
      "LiveRuntimeDomainTypedMappingV1.typedHostRuntimePriceHistoryResult";

  private static final Map<String, FieldSpec> FIELDS = fields();
  private static final Map<String, ControlSpec> CONTROLS = controls();
  private static final List<ControlSpec> PREFIX_CONTROLS = prefixes();
  private static final Set<Class<?>> PAINT_OVERRIDE_TYPES =
      immutableTypes(
          AccountPositionRowsViewV1.class,
          AccountActivityPanelViewV1.class,
          AccountCalendarBodyViewsV1.MonthBody.class,
          AccountCalendarBodyViewsV1.YearBody.class,
          AccountCalendarInspectorViewV1.class,
          AccountCalendarViewV1.class,
          AccountInspectorViewV1.class,
          Button.class,
          CompanyFilterPopoverV1.class,
          CompanyInspectorViewV1.class,
          CompanyNewsCardViewV1.class,
          CompanyNewsBoardViewV1.class,
          CompanyNewsDetailOverlayV1.class,
          CompanyRailViewV1.class,
          ContextHeaderViewV1.class,
          FloatingCompanyCardV1.class,
          FloatingWindowV1.class,
          GlyphButton.class,
          InlineTextNodeV1.class,
          MarketRankingOverlayPanelV1.class,
          MarketRailViewV1.class,
          MarketScreenerViewV1.class,
          MetricStripViewV1.class,
          NumericInputModalV1.class,
          OrdersDashboardViewV1.CardsBody.class,
          OrdersDashboardViewV1.class,
          OrdersInspectorViewV1.class,
          PortholeDeckViewV1.class,
          PriceChartCanvasV1.class,
          PriceChartViewV1.class,
          ProgressPanelViewV1.class,
          ReadOnlyDataViewV1.class,
          Row.class,
          ScrollView.class,
          SectorBreadthTableViewV1.class,
          SectorHeatmapV1.class,
          SignalBalanceViewV1.class,
          Surface.class,
          Table.class,
          Tabs.class,
          Text.class,
          TradingFormGroupViewV1.class,
          TradingModalScrimV1.class,
          TradingNavigationViewV1.class,
          TradingOverlayPanelV1.class,
          TradingPanelViewV1.class,
          TradingPositionCardViewV1.class,
          TradingSliderV1.class,
          TradingTextFieldV1.class,
          TradingTicketViewV1.class,
          TradingWorkstationHeaderViewV1.class,
          UiToggleSwitchV1.class,
          UiContainer.class,
          UiImage.class,
          UiPillV1.class);
  private static final Set<Class<?>> INPUT_OVERRIDE_TYPES =
      immutableTypes(
          AccountPositionRowsViewV1.class,
          Button.class,
          AccountCalendarBodyViewsV1.MonthBody.class,
          AccountCalendarBodyViewsV1.YearBody.class,
          CompanyFilterPopoverV1.class,
          CompanyRailViewV1.class,
          FloatingWindowV1.class,
          GlyphButton.class,
          MarketRailViewV1.class,
          OrdersDashboardViewV1.CardsBody.class,
          PriceChartCanvasV1.class,
          ScrollView.class,
          SectorHeatmapV1.class,
          Table.class,
          Tabs.class,
          TradingFormGroupViewV1.class,
          TradingPositionCardViewV1.class,
          TradingSliderV1.class,
          TradingTextFieldV1.class,
          UiToggleSwitchV1.class);
  private static final ThreadLocal<UiDataChainCollectorV1> ACTIVE_COLLECTOR =
      new ThreadLocal<UiDataChainCollectorV1>();

  private UiProductionDataChainV1() {}

  /** 打开一次仅覆盖当前线程场景构造的自动清单收集作用域。 */
  public static Scope collect(UiDataChainCollectorV1 collector) {
    if (collector == null) {
      throw new NullPointerException("collector");
    }
    if (ACTIVE_COLLECTOR.get() != null) {
      throw new IllegalStateException("nested production UI inventory collection is not allowed");
    }
    ACTIVE_COLLECTOR.set(collector);
    return new Scope();
  }

  /**
   * 把动态字段绑定到真实绘制节点并登记到当前清单收集器。
   *
   * <p>生产清单收集作用域内字段契约必须存在，否则立即失败，禁止让无来源/无消费者的节点进入 retained 树后才由运行时观察器发现。独立组件单测在作用域外仍可使用合成节点。
   */
  public static void bindField(UiNode node, String id) {
    FieldSpec spec = FIELDS.get(id);
    if (spec == null) {
      if (ACTIVE_COLLECTOR.get() == null) {
        // 独立组件单测可构造不带生产来源的合成节点；安装运行时 observer 后仍会同步报告未绑定。
        return;
      }
      throw new IllegalArgumentException("unregistered production UI field contract: " + id);
    }
    UiDataChainBindingV1 binding =
        UiDataChainBindingV1.field(
                spec.id,
                spec.surface,
                spec.source,
                spec.abiField,
                spec.parser,
                spec.id,
                UiDataChainBindingV1.HandlerV1.paint(paintHandlerOwner(node.getClass())))
            .viewport(spec.capacity, spec.overflowPolicy, spec.totalField, spec.visibleField)
            .build();
    node.bindDataChain(binding);
    record(binding);
  }

  /**
   * 把交互控件绑定到真实 paint/handleInput 方法并登记到当前清单收集器。
   *
   * <p>生产清单收集作用域内未知控件绑定立即拒绝，避免保留一个“看似可点、实际未接线”的控件。
   */
  public static void bindControl(UiNode node, String id) {
    ControlSpec spec = resolveControl(id);
    if (spec == null) {
      if (ACTIVE_COLLECTOR.get() == null) {
        // 合成单测不进入生产 inventory；生产场景收集和运行时 observer 均会拒绝遗漏的控件契约。
        return;
      }
      throw new IllegalArgumentException("unregistered production UI control contract: " + id);
    }
    UiDataChainBindingV1 binding =
        UiDataChainBindingV1.control(
                spec.id,
                spec.surface,
                spec.source,
                spec.abiField,
                spec.parser,
                spec.viewModelField,
                UiDataChainBindingV1.HandlerV1.paint(paintHandlerOwner(node.getClass())),
                UiDataChainBindingV1.HandlerV1.handleInput(inputHandlerOwner(node.getClass())),
                spec.actionId,
                spec.changedFields.toArray(new String[spec.changedFields.size()]))
            .build();
    node.bindDataChain(binding);
    record(binding);
  }

  public static boolean hasControl(String id) {
    return resolveControl(id) != null;
  }

  /**
   * 判断真实动作路由是否由任一生产控件契约声明。
   *
   * <p>运行时动作白名单只从本注册表派生，不再在诊断类里维护第二份 OPTION 常量列表；新增控件只要 绑定到本注册表就会自动获得合法路由，漏登记则在构造期和离线场景清单阶段失败。
   */
  public static boolean handlesAction(String actionId) {
    if (actionId == null || actionId.trim().isEmpty()) {
      return false;
    }
    for (ControlSpec spec : CONTROLS.values()) {
      if (spec.handlesAction(actionId)) {
        return true;
      }
    }
    for (ControlSpec spec : PREFIX_CONTROLS) {
      if (spec.handlesAction(actionId)) {
        return true;
      }
    }
    return false;
  }

  private static void record(UiDataChainBindingV1 binding) {
    UiDataChainCollectorV1 collector = ACTIVE_COLLECTOR.get();
    if (collector != null) {
      collector.record(binding);
    }
  }

  /** 解析运行期节点实际继承的绘制声明类，避免脚本类加载器禁止的反射查询。 */
  static Class<?> paintHandlerOwner(Class<?> nodeType) {
    return handlerOwner(nodeType, PAINT_OVERRIDE_TYPES, UiNode.class);
  }

  /** 解析运行期节点实际继承的命中声明类，避免脚本类加载器禁止的反射查询。 */
  static Class<?> inputHandlerOwner(Class<?> nodeType) {
    return handlerOwner(nodeType, INPUT_OVERRIDE_TYPES, UiNode.class);
  }

  private static Class<?> handlerOwner(
      Class<?> nodeType, Set<Class<?>> overrideTypes, Class<?> fallback) {
    requireUiNodeType(nodeType);
    for (Class<?> current = nodeType;
        current != null && UiNode.class.isAssignableFrom(current);
        current = current.getSuperclass()) {
      if (overrideTypes.contains(current)) {
        return current;
      }
    }
    return fallback;
  }

  private static void requireUiNodeType(Class<?> nodeType) {
    if (nodeType == null || !UiNode.class.isAssignableFrom(nodeType)) {
      throw new IllegalArgumentException("production handler owner must extend UiNode");
    }
  }

  private static Set<Class<?>> immutableTypes(Class<?>... types) {
    return Collections.unmodifiableSet(new HashSet<Class<?>>(Arrays.asList(types)));
  }

  private static ControlSpec resolveControl(String id) {
    if (id == null) {
      return null;
    }
    ControlSpec exact = CONTROLS.get(id);
    if (exact != null) {
      return exact;
    }
    for (ControlSpec prefix : PREFIX_CONTROLS) {
      if (id.startsWith(prefix.matchPrefix)) {
        return prefix;
      }
    }
    return null;
  }

  private static Map<String, FieldSpec> fields() {
    Map<String, FieldSpec> result = new LinkedHashMap<String, FieldSpec>();
    addField(
        result,
        "workspace.navigation",
        "shell",
        "RustCommittedSnapshot.navigation",
        "snapshot.navigation",
        PARSER_COMMITTED);
    addField(
        result,
        "workspace.header",
        "shell",
        "RustCommittedSnapshot.runtime",
        "snapshot.runtime",
        PARSER_COMMITTED);
    addField(
        result,
        "workspace.context.header",
        "shell",
        "RustCommittedSnapshot.market",
        "snapshot.markets",
        PARSER_MARKET);
    addField(
        result,
        "workspace.inspector",
        "shell",
        "RustCommittedSnapshot.runtime",
        "snapshot.runtime",
        PARSER_COMMITTED);
    addField(
        result,
        "workspace.campaign_pause",
        "shell",
        "RustCommittedSnapshot.runtime",
        "snapshot.runtime",
        PARSER_COMMITTED);
    addField(
        result,
        "watchlist.preferences",
        "market",
        "RustCommittedSnapshot.runtime",
        "snapshot.runtime",
        PARSER_COMMITTED);
    addViewportField(
        result,
        "market.watchlist.rows",
        "market",
        "RustCommittedSnapshot.market.rows",
        "snapshot.markets",
        PARSER_MARKET,
        64,
        "PAGE",
        "market.watchlist.total_count",
        "market.watchlist.visible_count");
    addViewportCounter(
        result,
        "market.watchlist.total_count",
        "market",
        "RustCommittedSnapshot.market.rows",
        "snapshot.markets",
        PARSER_MARKET);
    addViewportCounter(
        result,
        "market.watchlist.visible_count",
        "market",
        "RustCommittedSnapshot.market.rows",
        "snapshot.markets",
        PARSER_MARKET);
    addField(
        result,
        "market.rail.view",
        "market",
        "RustCommittedSnapshot.market",
        "snapshot.markets",
        PARSER_MARKET);
    addViewportField(
        result,
        "market.screener.rows",
        "market",
        "RustCommittedSnapshot.market.screener",
        "snapshot.markets",
        PARSER_MARKET,
        24,
        "PAGE",
        "market.screener.total_count",
        "market.screener.visible_count");
    addViewportCounter(
        result,
        "market.screener.total_count",
        "market",
        "RustCommittedSnapshot.market.screener",
        "snapshot.markets",
        PARSER_MARKET);
    addViewportCounter(
        result,
        "market.screener.visible_count",
        "market",
        "RustCommittedSnapshot.market.screener",
        "snapshot.markets",
        PARSER_MARKET);
    addField(
        result,
        "market.screener.tiles",
        "market",
        "RustCommittedSnapshot.market.sectors",
        "snapshot.markets",
        PARSER_MARKET);
    addField(
        result,
        "market.screener.view",
        "market",
        "RustCommittedSnapshot.market",
        "snapshot.markets",
        PARSER_MARKET);
    addField(
        result,
        "market.inspector",
        "market",
        "RustCommittedSnapshot.market",
        "snapshot.markets",
        PARSER_MARKET);
    addViewportField(
        result,
        "company.rail.rows",
        "company",
        "RustCommittedSnapshot.company.catalog",
        "snapshot.companies",
        PARSER_COMPANY,
        64,
        "PAGE",
        "company.rail.total_count",
        "company.rail.visible_count");
    addViewportCounter(
        result,
        "company.rail.total_count",
        "company",
        "RustCommittedSnapshot.company.catalog",
        "snapshot.companies",
        PARSER_COMPANY);
    addViewportCounter(
        result,
        "company.rail.visible_count",
        "company",
        "RustCommittedSnapshot.company.catalog",
        "snapshot.companies",
        PARSER_COMPANY);
    addField(
        result,
        "company.rail.search",
        "company",
        "RustCommittedSnapshot.company.catalog",
        "snapshot.companies",
        PARSER_COMPANY);
    addField(
        result,
        "company.research.content",
        "company",
        "RustCommittedSnapshot.company.research",
        "snapshot.companies",
        PARSER_COMPANY);
    addField(
        result,
        "company.research.page",
        "company",
        "RustCommittedSnapshot.company.research",
        "snapshot.companies",
        PARSER_COMPANY);
    addField(
        result,
        "company.research.total_pages",
        "company",
        "RustCommittedSnapshot.company.research",
        "snapshot.companies",
        PARSER_COMPANY);
    addViewportField(
        result,
        "chart.visible.window",
        "chart",
        "RustCommittedSnapshot.chart.visible_window",
        "snapshot.priceHistory",
        PARSER_HISTORY,
        240,
        "SCROLL",
        "chart.total_count",
        "chart.visible_count");
    addViewportCounter(
        result,
        "chart.total_count",
        "chart",
        "RustCommittedSnapshot.chart.history",
        "snapshot.priceHistory",
        PARSER_HISTORY);
    addViewportCounter(
        result,
        "chart.visible_count",
        "chart",
        "RustCommittedSnapshot.chart.history",
        "snapshot.priceHistory",
        PARSER_HISTORY);
    addField(
        result,
        "chart.mode",
        "chart",
        "RustCommittedSnapshot.chart",
        "snapshot.priceHistory",
        PARSER_HISTORY);
    addField(
        result,
        "chart.indicator",
        "chart",
        "RustCommittedSnapshot.chart",
        "snapshot.priceHistory",
        PARSER_HISTORY);
    addField(
        result,
        "chart.viewport",
        "chart",
        "RustCommittedSnapshot.chart",
        "snapshot.priceHistory",
        PARSER_HISTORY);
    addField(
        result,
        "ticket.side",
        "trading",
        "RustCommittedSnapshot.orderTicket",
        "snapshot.orderTicket",
        PARSER_TYPED);
    addField(
        result,
        "ticket.mode",
        "trading",
        "RustCommittedSnapshot.orderTicket",
        "snapshot.orderTicket",
        PARSER_TYPED);
    addField(
        result,
        "ticket.financing",
        "trading",
        "RustCommittedSnapshot.orderTicket",
        "snapshot.orderTicket",
        PARSER_TYPED);
    addField(
        result,
        "ticket.leverage",
        "trading",
        "RustCommittedSnapshot.orderTicket",
        "snapshot.orderTicket",
        PARSER_TYPED);
    addField(
        result,
        "ticket.quantity",
        "trading",
        "RustCommittedSnapshot.orderTicket",
        "snapshot.orderTicket",
        PARSER_TYPED);
    addField(
        result,
        "ticket.price",
        "trading",
        "RustCommittedSnapshot.orderTicket",
        "snapshot.orderTicket",
        PARSER_TYPED);
    addField(
        result,
        "ticket.execution",
        "trading",
        "RustCommittedSnapshot.orderTicket",
        "snapshot.orderTicket",
        PARSER_TYPED);
    addField(
        result,
        "ticket.auto_batch",
        "trading",
        "RustCommittedSnapshot.orderTicket",
        "snapshot.orderTicket",
        PARSER_TYPED);
    addField(
        result,
        "ticket.preview",
        "trading",
        "RustCommittedSnapshot.orderTicket",
        "snapshot.orderTicket",
        PARSER_TYPED);
    addField(
        result,
        "ticket.submit.enabled",
        "trading",
        "RustCommittedSnapshot.orderTicket",
        "snapshot.orderTicket",
        PARSER_TYPED);
    addField(
        result,
        "position.close",
        "trading",
        "RustCommittedSnapshot.positions",
        "snapshot.positions",
        PARSER_TYPED);
    addField(
        result,
        "position.exit_plan",
        "trading",
        "RustCommittedSnapshot.positions",
        "snapshot.positions",
        PARSER_TYPED);
    addField(
        result,
        "exit_plan.modal",
        "overlay",
        "RustCommittedSnapshot.exitPlan",
        "snapshot.exitPlan",
        PARSER_TYPED);
    addField(
        result,
        "exit_plan.mode",
        "overlay",
        "RustCommittedSnapshot.exitPlan",
        "snapshot.exitPlan",
        PARSER_TYPED);
    addField(
        result,
        "exit_plan.basis",
        "overlay",
        "RustCommittedSnapshot.exitPlan",
        "snapshot.exitPlan",
        PARSER_TYPED);
    addField(
        result,
        "exit_plan.price",
        "overlay",
        "RustCommittedSnapshot.exitPlan",
        "snapshot.exitPlan",
        PARSER_TYPED);
    addField(
        result,
        "exit_plan.percent",
        "overlay",
        "RustCommittedSnapshot.exitPlan",
        "snapshot.exitPlan",
        PARSER_TYPED);
    addField(
        result,
        "exit_plan.distance",
        "overlay",
        "RustCommittedSnapshot.exitPlan",
        "snapshot.exitPlan",
        PARSER_TYPED);
    addField(
        result,
        "exit_plan.ratio",
        "overlay",
        "RustCommittedSnapshot.exitPlan",
        "snapshot.exitPlan",
        PARSER_TYPED);
    addField(
        result,
        "exit_plan.tif",
        "overlay",
        "RustCommittedSnapshot.exitPlan",
        "snapshot.exitPlan",
        PARSER_TYPED);
    addField(
        result,
        "exit_plan.summary",
        "overlay",
        "RustCommittedSnapshot.exitPlan",
        "snapshot.exitPlan",
        PARSER_TYPED);
    addField(
        result,
        "exit_plan.apply",
        "overlay",
        "RustCommittedSnapshot.exitPlan",
        "snapshot.exitPlan",
        PARSER_TYPED);
    addField(
        result,
        "numeric_input.state",
        "overlay",
        "RustCommittedSnapshot.uiState",
        "viewModel.numericInput",
        PARSER_TYPED);
    addField(
        result,
        "numeric_input.value",
        "overlay",
        "RustCommittedSnapshot.uiState",
        "viewModel.numericInput",
        PARSER_TYPED);
    addField(
        result,
        "company_migration.state",
        "overlay",
        "RustCommittedSnapshot.companyMigration",
        "snapshot.companyMigration",
        PARSER_COMPANY);
    addField(
        result,
        "company_migration.action",
        "overlay",
        "RustCommittedSnapshot.companyMigration",
        "snapshot.companyMigration",
        PARSER_COMPANY);
    addViewportField(
        result,
        "orders.rows",
        "orders",
        "RustCommittedSnapshot.account.orders",
        "snapshot.orders",
        PARSER_ORDER,
        32,
        "PAGE",
        "orders.total_count",
        "orders.visible_count");
    addViewportCounter(
        result,
        "orders.total_count",
        "orders",
        "RustCommittedSnapshot.account.orders",
        "snapshot.orders",
        PARSER_ORDER);
    addViewportCounter(
        result,
        "orders.visible_count",
        "orders",
        "RustCommittedSnapshot.account.orders",
        "snapshot.orders",
        PARSER_ORDER);
    addField(
        result,
        "orders.filter",
        "orders",
        "RustCommittedSnapshot.account.orders",
        "snapshot.orders",
        PARSER_ORDER);
    addField(
        result,
        "orders.history",
        "orders",
        "RustCommittedSnapshot.account.orders",
        "snapshot.orders",
        PARSER_ORDER);
    addField(
        result,
        "orders.selected",
        "orders",
        "RustCommittedSnapshot.account.orders",
        "snapshot.orders",
        PARSER_ORDER);
    addField(
        result,
        "orders.dashboard",
        "orders",
        "RustCommittedSnapshot.account.orders",
        "snapshot.orders",
        PARSER_ORDER);
    addField(
        result,
        "orders.filters",
        "orders",
        "RustCommittedSnapshot.account.orders",
        "snapshot.orders",
        PARSER_ORDER);
    addField(
        result,
        "orders.inspector",
        "orders",
        "RustCommittedSnapshot.account.orders",
        "snapshot.orders",
        PARSER_ORDER);
    addField(
        result,
        "orders.slices",
        "orders",
        "RustCommittedSnapshot.account.orders",
        "snapshot.orders",
        PARSER_ORDER);
    addField(
        result,
        "account.summary",
        "account",
        "RustCommittedSnapshot.account",
        "snapshot.account",
        PARSER_TYPED);
    addField(
        result,
        "account.positions",
        "account",
        "RustCommittedSnapshot.account",
        "snapshot.account",
        PARSER_TYPED);
    addField(
        result,
        "account.wallet",
        "account",
        "RustCommittedSnapshot.account",
        "snapshot.account",
        PARSER_TYPED);
    addField(
        result,
        "account.ledger",
        "account",
        "RustCommittedSnapshot.account.ledger",
        "snapshot.account",
        PARSER_TYPED);
    addField(
        result,
        "account.fills",
        "account",
        "RustCommittedSnapshot.account.fills",
        "snapshot.account",
        PARSER_TYPED);
    addField(
        result,
        "account.calendar",
        "account",
        "RustCommittedSnapshot.account.dailyHistory",
        "snapshot.account",
        PARSER_TYPED);
    addViewportField(
        result,
        "account.activity.rows",
        "account",
        "RustCommittedSnapshot.account.activity",
        "snapshot.account",
        PARSER_TYPED,
        32,
        "PAGE",
        "account.activity.total_count",
        "account.activity.visible_count");
    addViewportCounter(
        result,
        "account.activity.total_count",
        "account",
        "RustCommittedSnapshot.account.activity",
        "snapshot.account",
        PARSER_TYPED);
    addViewportCounter(
        result,
        "account.activity.visible_count",
        "account",
        "RustCommittedSnapshot.account.activity",
        "snapshot.account",
        PARSER_TYPED);
    addField(
        result,
        "account.activity.mode",
        "account",
        "RustCommittedSnapshot.account.activity",
        "snapshot.account",
        PARSER_TYPED);
    addField(
        result, "risk.summary", "risk", "RustCommittedSnapshot.risk", "snapshot.risk", PARSER_RISK);
    addViewportField(
        result,
        "risk.timeline",
        "risk",
        "RustCommittedSnapshot.risk.timeline",
        "snapshot.risk",
        PARSER_RISK,
        20,
        "PAGE",
        "risk.timeline.total_count",
        "risk.timeline.visible_count");
    addViewportCounter(
        result,
        "risk.timeline.total_count",
        "risk",
        "RustCommittedSnapshot.risk.timeline",
        "snapshot.risk",
        PARSER_RISK);
    addViewportCounter(
        result,
        "risk.timeline.visible_count",
        "risk",
        "RustCommittedSnapshot.risk.timeline",
        "snapshot.risk",
        PARSER_RISK);
    addField(
        result,
        "diagnostics.runtime",
        "diagnostics",
        "RustCommittedSnapshot.runtime",
        "snapshot.runtime",
        PARSER_COMMITTED);
    addField(
        result,
        "diagnostics.persistence",
        "diagnostics",
        "RustCommittedSnapshot.persistence",
        "snapshot.persistence",
        PARSER_COMMITTED);
    addField(
        result,
        "diagnostics.market_health",
        "diagnostics",
        "RustCommittedSnapshot.market",
        "snapshot.markets",
        PARSER_MARKET);
    addField(
        result,
        "diagnostics.risk_timeline",
        "diagnostics",
        "RustCommittedSnapshot.risk.timeline",
        "snapshot.risk",
        PARSER_RISK);
    return Collections.unmodifiableMap(result);
  }

  private static Map<String, ControlSpec> controls() {
    Map<String, ControlSpec> result = new LinkedHashMap<String, ControlSpec>();
    addControl(
        result,
        "instrument",
        "shell",
        "workspace.navigation",
        "sxb.workspace:instrument",
        "workspace.navigation");
    addControl(
        result,
        "markets",
        "shell",
        "workspace.navigation",
        "sxb.workspace:markets",
        "workspace.navigation");
    addControl(
        result,
        "orders",
        "shell",
        "workspace.navigation",
        "sxb.workspace:orders",
        "workspace.navigation");
    addControl(
        result,
        "account",
        "shell",
        "workspace.navigation",
        "sxb.workspace:account",
        "workspace.navigation");
    addControl(
        result,
        "company_research",
        "shell",
        "workspace.navigation",
        "sxb.workspace:company_research",
        "workspace.navigation");
    addControl(
        result,
        "porthole",
        "shell",
        "workspace.navigation",
        "sxb.workspace:porthole",
        "workspace.navigation");
    addControl(
        result,
        "trade-director",
        "shell",
        "workspace.navigation",
        "sxb.workspace:trade-director",
        "workspace.navigation");
    addControl(
        result,
        "index",
        "shell",
        "workspace.navigation",
        "sxb.workspace:index",
        "workspace.navigation");
    addControl(
        result,
        "diagnostics",
        "shell",
        "workspace.navigation",
        "sxb.workspace:diagnostics",
        "workspace.navigation");
    addControl(
        result,
        "inspector",
        "shell",
        "workspace.inspector",
        "sxb.inspector.toggle",
        "workspace.inspector");
    addControl(
        result,
        "campaign_pause",
        "shell",
        "workspace.campaign_pause",
        "sxb.workstation.pause.toggle",
        "workspace.campaign_pause");
    addControl(
        result,
        "shell.close",
        "shell",
        "workspace.navigation",
        "sxb.close",
        "workspace.navigation");
    addControl(
        result,
        "context-watchlist-toggle",
        "shell",
        "watchlist.preferences",
        "sxb.watchlist.toggle",
        "watchlist.preferences");
    addControl(
        result,
        "sxb.company.migration.review",
        "overlay",
        "company_migration.state",
        "sxb.company.migration.review",
        "company_migration.state");
    addControl(
        result,
        "sxb.asset.filter.WATCHLIST",
        "market",
        "market.rail.view",
        "sxb.asset.filter.WATCHLIST",
        "market.rail.view");
    addControl(
        result,
        "sxb.asset.filter.STOCKS",
        "market",
        "market.rail.view",
        "sxb.asset.filter.STOCKS",
        "market.rail.view");
    addControl(
        result,
        "sxb.asset.filter.POSITIONS",
        "market",
        "market.rail.view",
        "sxb.asset.filter.POSITIONS",
        "market.rail.view");
    addControl(
        result,
        "sxb.market.sort.change",
        "market",
        "market.rail.view",
        "sxb.market.sort.change",
        "market.rail.view");
    addControl(
        result,
        "sxb.market.sort.market_cap",
        "market",
        "market.rail.view",
        "sxb.market.sort.market_cap",
        "market.rail.view");
    addControl(
        result,
        "sxb.market.group.faction",
        "market",
        "market.rail.view",
        "sxb.market.group.faction",
        "market.rail.view");
    addControl(
        result,
        "sxb.market.period.cycle",
        "market",
        "market.rail.view",
        "sxb.market.period.cycle",
        "market.rail.view");
    addControl(
        result,
        "@market-page-previous",
        "market",
        "market.watchlist.visible_count",
        "sxb.market.page.previous",
        "market.watchlist.visible_count");
    addControl(
        result,
        "@market-page-next",
        "market",
        "market.watchlist.visible_count",
        "sxb.market.page.next",
        "market.watchlist.visible_count");
    addControl(
        result,
        "@market-row-select",
        "market",
        "market.rail.view",
        "sxb.select-market:*",
        "market.rail.view");
    addControl(
        result,
        "@market-row-watchlist",
        "market",
        "market.watchlist.rows",
        "sxb.watchlist.toggle:*",
        "market.watchlist.rows",
        "market.watchlist.total_count");
    addControl(
        result,
        "company-rail-search",
        "company",
        "company.rail.search",
        "sxb.company.search.apply",
        "company.rail.search");
    addControl(
        result,
        "sxb.company.faction.cycle",
        "company",
        "company.rail.rows",
        "sxb.company.faction.cycle",
        "company.rail.rows");
    addControl(
        result,
        "sxb.company.industry.cycle",
        "company",
        "company.rail.rows",
        "sxb.company.industry.cycle",
        "company.rail.rows");
    addControl(
        result,
        "sxb.company.status.cycle",
        "company",
        "company.rail.rows",
        "sxb.company.status.cycle",
        "company.rail.rows");
    addControl(
        result,
        "company-clear-filters",
        "company",
        "company.rail.rows",
        "sxb.company.filters.clear",
        "company.rail.rows");
    addControl(
        result,
        COMPANY_FILTER_OPTION_BINDING,
        "company",
        "company.rail.rows",
        "sxb.company.faction.select:*|sxb.company.industry.select:*",
        "company.rail.rows");
    addControl(
        result,
        "@company-page-previous",
        "company",
        "company.rail.visible_count",
        "sxb.market.page.previous",
        "company.rail.visible_count");
    addControl(
        result,
        "@company-page-next",
        "company",
        "company.rail.visible_count",
        "sxb.market.page.next",
        "company.rail.visible_count");
    addControl(
        result,
        "@company-row-select",
        "company",
        "company.rail.rows",
        "sxb.select-market:*|sxb.select-company-catalog:*",
        "company.rail.rows");
    addControl(
        result,
        "@market-view-tab",
        "market",
        "market.screener.view",
        "sxb.market.screener.view:*",
        "market.screener.view");
    addControl(
        result,
        "market-heat-scope-industry",
        "market",
        "market.screener.tiles",
        "sxb.market.heatmap.industry",
        "market.screener.tiles");
    addControl(
        result,
        "market-heat-scope-company",
        "market",
        "market.screener.tiles",
        "sxb.market.heatmap.company",
        "market.screener.tiles");
    // 排行浮层按钮只打开当前权重的板块/公司排行；真正行动作仍由浮层内共享表格回传原行情 option。
    addControl(
        result,
        "market-open-ranking",
        "market",
        "market.screener.rows",
        "sxb.market.ranking.open",
        "market.screener.rows");
    // 公司热力图可按行业直接重选，按钮只负责打开浮窗；具体选项通过已有行业前缀提交。
    addControl(
        result,
        "market-industry-filter",
        "market",
        "market.screener.rows",
        "sxb.market.industry.filter",
        "market.screener.rows");
    addControl(
        result,
        MARKET_INDUSTRY_FILTER_OPTION_BINDING,
        "market",
        "market.screener.rows",
        "sxb.market.screener.sector:*",
        "market.screener.rows");
    addControl(
        result,
        "market-sort-change",
        "market",
        "market.screener.rows",
        "sxb.market.sort.change",
        "market.screener.rows");
    addControl(
        result,
        "market-sort-cap",
        "market",
        "market.screener.rows",
        "sxb.market.sort.market_cap",
        "market.screener.rows");
    addControl(
        result,
        "market-group-faction",
        "market",
        "market.screener.rows",
        "sxb.market.group.faction",
        "market.screener.rows");
    addControl(
        result,
        "market-period",
        "market",
        "market.screener.rows",
        "sxb.market.period.cycle",
        "market.screener.rows");
    addControl(
        result,
        "market-clear-sector",
        "market",
        "market.screener.rows",
        "sxb.market.screener.clear_sector",
        "market.screener.rows");
    addControl(
        result,
        "@market-screener-previous",
        "market",
        "market.screener.visible_count",
        "sxb.market.screener.page.previous",
        "market.screener.visible_count");
    addControl(
        result,
        "@market-screener-next",
        "market",
        "market.screener.visible_count",
        "sxb.market.screener.page.next",
        "market.screener.visible_count");
    addControl(
        result,
        "@market-screener-row-select",
        "market",
        "market.screener.rows",
        "sxb.market.screener.select:*|sxb.market.screener.sector:*",
        "market.screener.rows");
    addControl(
        result,
        "@market-screener-heat-select",
        "market",
        "market.screener.tiles",
        "sxb.market.screener.sector:*|sxb.market.screener.select:*",
        "market.screener.tiles");
    // 公司热力图非模态浮卡绑定：关闭只收卡片，进入交易沿用选股动作，自选按钮沿用统一开关。
    addControl(
        result,
        "@market-company-card-close",
        "market",
        "market.screener.tiles",
        "sxb.market.company.card.close",
        "market.screener.tiles");
    addControl(
        result,
        "@market-company-card-enter-trade",
        "market",
        "market.screener.tiles",
        "sxb.select-market:*",
        "market.screener.tiles");
    addControl(
        result,
        "@market-company-card-watchlist",
        "market",
        "watchlist.preferences",
        "sxb.watchlist.toggle",
        "watchlist.preferences",
        "market.watchlist.rows",
        "market.screener.tiles");
    // 关闭排行只恢复行情页，不修改当前行业筛选或列表/热力图模式。
    addControl(
        result,
        "@market-ranking-close",
        "market",
        "market.screener.rows",
        "sxb.market.ranking.close",
        "market.screener.rows");
    addControl(
        result,
        "sxb.chart.mode.cycle",
        "chart",
        "chart.mode",
        "sxb.chart.mode.cycle",
        "chart.mode");
    addControl(
        result,
        "sxb.chart.period.DAY",
        "chart",
        "chart.viewport",
        "sxb.chart.period.DAY",
        "chart.viewport");
    addControl(
        result,
        "sxb.chart.period.WEEK",
        "chart",
        "chart.viewport",
        "sxb.chart.period.WEEK",
        "chart.viewport");
    addControl(
        result,
        "sxb.chart.period.MONTH",
        "chart",
        "chart.viewport",
        "sxb.chart.period.MONTH",
        "chart.viewport");
    addControl(
        result,
        "sxb.chart.period.YEAR",
        "chart",
        "chart.viewport",
        "sxb.chart.period.YEAR",
        "chart.viewport");
    addControl(
        result,
        "sxb.chart.range.1m",
        "chart",
        "chart.viewport",
        "sxb.chart.range.1m",
        "chart.viewport");
    addControl(
        result,
        "sxb.chart.range.3m",
        "chart",
        "chart.viewport",
        "sxb.chart.range.3m",
        "chart.viewport");
    addControl(
        result,
        "sxb.chart.range.1y",
        "chart",
        "chart.viewport",
        "sxb.chart.range.1y",
        "chart.viewport");
    addControl(
        result,
        "sxb.chart.range.all",
        "chart",
        "chart.viewport",
        "sxb.chart.range.all",
        "chart.viewport");
    addControl(
        result,
        "sxb.chart.follow",
        "chart",
        "chart.viewport",
        "sxb.chart.follow",
        "chart.viewport");
    addControl(
        result, "sxb.chart.reset", "chart", "chart.viewport", "sxb.chart.reset", "chart.viewport");
    addControl(
        result,
        "sxb.chart.indicator.cycle",
        "chart",
        "chart.indicator",
        "sxb.chart.indicator.cycle",
        "chart.indicator");
    addControl(
        result,
        "sxb.chart.indicator.kdj",
        "chart",
        "chart.indicator",
        "sxb.chart.indicator.kdj",
        "chart.indicator");
    addControl(
        result,
        "sxb.chart.indicator.macd",
        "chart",
        "chart.indicator",
        "sxb.chart.indicator.macd",
        "chart.indicator");
    addControl(
        result,
        "sxb.chart.indicator.volume",
        "chart",
        "chart.indicator",
        "sxb.chart.indicator.volume",
        "chart.indicator");
    addControl(
        result,
        "sxb.chart.period.cycle",
        "chart",
        "chart.viewport",
        "sxb.chart.period.cycle",
        "chart.viewport");
    addControl(
        result,
        "@chart-canvas",
        "chart",
        "chart.visible.window",
        "sxb.chart.viewport.input",
        "chart.visible.window",
        "chart.viewport");
    addControl(
        result,
        "sxb.watchlist.toggle",
        "market",
        "watchlist.preferences",
        "sxb.watchlist.toggle",
        "watchlist.preferences",
        "market.watchlist.rows");
    addControl(
        result, "ticket-buy", "trading", "ticket.side", "sxb.ticket.side.buy", "ticket.side");
    addControl(
        result, "ticket-sell", "trading", "ticket.side", "sxb.ticket.side.sell", "ticket.side");
    addControl(
        result,
        "ticket-financing",
        "trading",
        "ticket.financing",
        "sxb.ticket.financing.toggle",
        "ticket.financing");
    addControl(
        result,
        "ticket-leverage-slider",
        "trading",
        "ticket.leverage",
        "sxb.ticket.financing.leverage",
        "ticket.leverage");
    addControl(
        result,
        "ticket-mode-market",
        "trading",
        "ticket.mode",
        "sxb.ticket.mode.market",
        "ticket.mode");
    addControl(
        result,
        "ticket-mode-limit",
        "trading",
        "ticket.mode",
        "sxb.ticket.mode.limit",
        "ticket.mode");
    addControl(
        result,
        "ticket-quantity-minus",
        "trading",
        "ticket.quantity",
        "sxb.ticket.quantity.minus",
        "ticket.quantity");
    addControl(
        result,
        "ticket-quantity-input",
        "trading",
        "ticket.quantity",
        "sxb.ticket.quantity.input",
        "ticket.quantity");
    addControl(
        result,
        "ticket-quantity-plus",
        "trading",
        "ticket.quantity",
        "sxb.ticket.quantity.plus",
        "ticket.quantity");
    addControl(
        result,
        "ticket-quantity-max",
        "trading",
        "ticket.quantity",
        "sxb.ticket.quantity.fill",
        "ticket.quantity");
    addControl(
        result,
        "ticket-price-input",
        "trading",
        "ticket.price",
        "sxb.ticket.price.input",
        "ticket.price");
    addControl(
        result,
        "ticket-price-minus",
        "trading",
        "ticket.price",
        "sxb.ticket.price.minus",
        "ticket.price");
    addControl(
        result,
        "ticket-price-plus",
        "trading",
        "ticket.price",
        "sxb.ticket.price.plus",
        "ticket.price");
    addControl(
        result,
        "ticket-price-last",
        "trading",
        "ticket.price",
        "sxb.ticket.price.last",
        "ticket.price");
    addControl(
        result,
        "ticket-execution-auto",
        "trading",
        "ticket.auto_batch",
        "sxb.ticket.auto_batch",
        "ticket.auto_batch");
    addControl(
        result,
        "ticket-execution-day",
        "trading",
        "ticket.execution",
        "sxb.ticket.tif.day",
        "ticket.execution");
    addControl(
        result,
        "ticket-execution-gtc",
        "trading",
        "ticket.execution",
        "sxb.ticket.tif.gtc",
        "ticket.execution");
    addControl(
        result,
        "ticket-submit",
        "trading",
        "ticket.preview",
        "sxb.ticket.preview",
        "ticket.preview");
    addControl(
        result,
        "ticket-sell-all",
        "trading",
        "position.close",
        "sxb.sell_all.*|sxb.stop_all",
        "position.close");
    addControl(
        result,
        "position-card-left-action",
        "trading",
        "position.exit_plan",
        "sxb.position.exit_plan|sxb.ticket.auto_batch.cancel",
        "position.exit_plan");
    addControl(
        result,
        "position-card-close",
        "trading",
        "position.close",
        "sxb.position.close",
        "position.close");
    addControl(
        result,
        "exit-plan-basis-percent",
        "overlay",
        "exit_plan.basis",
        "sxb.exit.plan.basis.RETURN_PERCENT",
        "exit_plan.basis");
    addControl(
        result,
        "exit-plan-basis-price",
        "overlay",
        "exit_plan.basis",
        "sxb.exit.plan.basis.ABSOLUTE_PRICE",
        "exit_plan.basis");
    addControl(
        result,
        "exit-plan-percent-input",
        "overlay",
        "exit_plan.percent",
        "sxb.exit.plan.percent.input",
        "exit_plan.percent");
    addControl(
        result,
        "exit-plan-price-input",
        "overlay",
        "exit_plan.price",
        "sxb.exit.plan.price.input",
        "exit_plan.price");
    addControl(
        result,
        "exit-plan-quantity-edit",
        "overlay",
        "exit_plan.ratio",
        "sxb.exit.plan.quantity.edit",
        "exit_plan.ratio");
    addControl(
        result,
        "exit-plan-mode-TAKE_PROFIT",
        "overlay",
        "exit_plan.mode",
        "sxb.exit.plan.mode.TAKE_PROFIT",
        "exit_plan.mode");
    addControl(
        result,
        "exit-plan-mode-STOP_LOSS",
        "overlay",
        "exit_plan.mode",
        "sxb.exit.plan.mode.STOP_LOSS",
        "exit_plan.mode");
    addControl(
        result,
        "exit-plan-mode-TRAILING_STOP",
        "overlay",
        "exit_plan.mode",
        "sxb.exit.plan.mode.TRAILING_STOP",
        "exit_plan.mode");
    addControl(
        result,
        "exit-plan-distance-200",
        "overlay",
        "exit_plan.distance",
        "sxb.exit.plan.distance.200",
        "exit_plan.distance");
    addControl(
        result,
        "exit-plan-distance-500",
        "overlay",
        "exit_plan.distance",
        "sxb.exit.plan.distance.500",
        "exit_plan.distance");
    addControl(
        result,
        "exit-plan-distance-1000",
        "overlay",
        "exit_plan.distance",
        "sxb.exit.plan.distance.1000",
        "exit_plan.distance");
    addControl(
        result,
        "exit-plan-tif-day",
        "overlay",
        "exit_plan.tif",
        "sxb.exit.plan.tif.day",
        "exit_plan.tif");
    addControl(
        result,
        "exit-plan-tif-gtc",
        "overlay",
        "exit_plan.tif",
        "sxb.exit.plan.tif.gtc",
        "exit_plan.tif");
    addControl(
        result,
        "exit-plan-cancel",
        "overlay",
        "exit_plan.modal",
        "sxb.exit.plan.cancel",
        "exit_plan.modal");
    addControl(
        result,
        "exit-plan-apply",
        "overlay",
        "exit_plan.apply",
        "sxb.exit.plan.apply",
        "exit_plan.apply");
    addControl(
        result,
        "company-migration-confirm",
        "overlay",
        "company_migration.action",
        "sxb.company.migration.confirm",
        "company_migration.action");
    addControl(
        result,
        "company-migration-cancel",
        "overlay",
        "company_migration.action",
        "sxb.company.migration.close",
        "company_migration.action");
    addControl(
        result,
        "company-migration-refresh",
        "overlay",
        "company_migration.action",
        "sxb.company.migration.refresh",
        "company_migration.action");
    addControl(
        result,
        "company-migration-close",
        "overlay",
        "company_migration.action",
        "sxb.company.migration.close",
        "company_migration.action");
    addControl(
        result,
        "company-migration-continue",
        "overlay",
        "company_migration.action",
        "sxb.company.migration.close",
        "company_migration.action");
    addControl(
        result,
        "@numeric-clear",
        "overlay",
        "numeric_input.value",
        "numeric.input.clear",
        "numeric_input.value");
    addControl(
        result,
        "@numeric-cancel",
        "overlay",
        "numeric_input.state",
        "numeric.input.cancel",
        "numeric_input.state");
    addControl(
        result,
        "@numeric-confirm",
        "overlay",
        "numeric_input.state",
        "numeric.input.confirm",
        "numeric_input.state");
    addControl(
        result,
        "@numeric-input",
        "overlay",
        "numeric_input.value",
        "numeric.input.change",
        "numeric_input.value");
    addControl(
        result,
        "wallet-deposit-input",
        "account",
        "account.wallet",
        "sxb.wallet.deposit.input",
        "account.wallet");
    addControl(
        result,
        "wallet-amount-input",
        "account",
        "account.wallet",
        "sxb.wallet.amount.input",
        "account.wallet");
    addControl(
        result,
        "wallet-deposit-submit",
        "account",
        "account.wallet",
        "sxb.wallet.deposit.inline",
        "account.wallet");
    addControl(
        result,
        "wallet-withdraw-input",
        "account",
        "account.wallet",
        "sxb.wallet.withdraw.input",
        "account.wallet");
    addControl(
        result,
        "wallet-withdraw-submit",
        "account",
        "account.wallet",
        "sxb.wallet.withdraw.inline",
        "account.wallet");
    addControl(
        result,
        "wallet-deposit-preset",
        "account",
        "account.wallet",
        "sxb.wallet.deposit.1000",
        "account.wallet");
    addControl(
        result,
        "wallet-withdraw-preset",
        "account",
        "account.wallet",
        "sxb.wallet.withdraw.1000",
        "account.wallet");
    addControl(
        result,
        "account-wallet-preset-1k",
        "account",
        "account.wallet",
        "sxb.account.wallet.preset:1k",
        "account.wallet");
    addControl(
        result,
        "account-wallet-preset-10k",
        "account",
        "account.wallet",
        "sxb.account.wallet.preset:10k",
        "account.wallet");
    addControl(
        result,
        "account-wallet-preset-all",
        "account",
        "account.wallet",
        "sxb.account.wallet.preset:all",
        "account.wallet");
    addControl(
        result,
        "account-repay-debt",
        "account",
        "risk.summary",
        "sxb.account.repay.debt",
        "risk.summary",
        "account.wallet");
    addControl(
        result,
        "open-trading-calendar",
        "account",
        "account.calendar",
        "sxb.account.calendar.open",
        "account.calendar");
    addControl(
        result,
        "cancel-selected-order",
        "orders",
        "orders.selected",
        "sxb.cancel:*",
        "orders.selected",
        "orders.rows");
    addControl(
        result,
        "order-view",
        "orders",
        "orders.history",
        "sxb.orders.history.toggle",
        "orders.history",
        "orders.rows");
    addControl(
        result,
        "order-filter",
        "orders",
        "orders.filter",
        "sxb.orders.filter.cycle",
        "orders.filter",
        "orders.rows");
    addControl(
        result,
        "@order-row-select",
        "orders",
        "orders.selected",
        "sxb.order.select.*",
        "orders.selected");
    addControl(
        result,
        "@orders-card-select",
        "orders",
        "orders.selected",
        "sxb.order.select.*",
        "orders.selected");
    addControl(
        result,
        "orders-tab-0",
        "orders",
        "orders.history",
        "sxb.orders.history.toggle",
        "orders.history",
        "orders.rows");
    addControl(
        result,
        "orders-tab-1",
        "orders",
        "orders.history",
        "sxb.orders.history.toggle",
        "orders.history",
        "orders.rows");
    for (int index = 0; index < 5; index++) {
      addControl(
          result,
          "orders-filter-" + index,
          "orders",
          "orders.filters",
          "sxb.orders.filter.*",
          "orders.filters",
          "orders.rows");
    }
    addControl(
        result,
        "orders-sort-recent",
        "orders",
        "orders.rows",
        "sxb.orders.sort.recent",
        "orders.rows");
    addControl(
        result,
        "orders-search",
        "orders",
        "orders.filters",
        "sxb.orders.search.apply",
        "orders.filters",
        "orders.rows");
    addControl(
        result,
        "view-selected-order-company",
        "orders",
        "orders.selected",
        "sxb.orders.view_company:*",
        "orders.selected");
    addControl(
        result,
        "@account-activity-tab",
        "account",
        "account.activity.mode",
        "sxb.account.activity:*",
        "account.activity.mode",
        "account.calendar");
    addControl(
        result,
        "@account-activity-previous",
        "account",
        "account.activity.visible_count",
        "sxb.account.activity.page.previous",
        "account.activity.visible_count");
    addControl(
        result,
        "@account-activity-next",
        "account",
        "account.activity.visible_count",
        "sxb.account.activity.page.next",
        "account.activity.visible_count");
    addControl(
        result,
        "account-calendar-previous",
        "account",
        "account.calendar",
        "sxb.account.calendar.previous",
        "account.calendar");
    addControl(
        result,
        "account-calendar-next",
        "account",
        "account.calendar",
        "sxb.account.calendar.next",
        "account.calendar");
    addControl(
        result,
        "account-calendar-close",
        "account",
        "account.calendar",
        "sxb.account.calendar.close",
        "account.calendar");
    addControl(
        result,
        "@account-calendar-day",
        "account",
        "account.calendar",
        "sxb.account.calendar.day:*",
        "account.calendar");
    addControl(
        result,
        "@account-calendar-month-grid",
        "account",
        "account.calendar",
        "sxb.account.calendar.day:*",
        "account.calendar");
    addControl(
        result,
        "@account-calendar-year-grid",
        "account",
        "account.calendar",
        "sxb.account.calendar.day:*",
        "account.calendar");
    addControl(
        result,
        "@account-calendar-scope",
        "account",
        "account.calendar",
        "sxb.account.calendar.scope:*",
        "account.calendar");
    addControl(
        result,
        "@account-calendar-metric",
        "account",
        "account.calendar",
        "sxb.account.calendar.metric:*",
        "account.calendar");
    addControl(
        result,
        "@account-positions-filter",
        "account",
        "account.positions",
        "sxb.account.positions.filter:*",
        "account.positions");
    addControl(
        result,
        "@account-positions-all",
        "account",
        "account.positions",
        "sxb.account.positions.filter:all",
        "account.positions");
    addControl(
        result,
        "@account-position-row",
        "account",
        "account.positions",
        "sxb.account.position.select:*",
        "account.positions");
    addControl(
        result,
        "market-enter-trade",
        "market",
        "market.inspector",
        "sxb.select-market:*",
        "market.inspector");
    addControl(
        result,
        "market-watchlist",
        "market",
        "watchlist.preferences",
        "sxb.watchlist.toggle",
        "watchlist.preferences",
        "market.watchlist.rows");
    addControl(
        result,
        "@company-research-tab",
        "company",
        "company.research.content",
        "company.research.tab",
        "company.research.content");
    addControl(
        result,
        "@company-news-previous",
        "company",
        "company.research.page",
        "sxb.company.news.page.previous",
        "company.research.page");
    addControl(
        result,
        "@company-news-next",
        "company",
        "company.research.page",
        "sxb.company.news.page.next",
        "company.research.page");
    addControl(
        result,
        "@company-news-open",
        "company",
        "company.research.content",
        "sxb.company.news.open:*",
        "company.research.content");
    addControl(
        result,
        "@company-news-filter",
        "company",
        "company.research.content",
        "sxb.company.news.filter:*",
        "company.research.content");
    addControl(
        result,
        "@company-news-view-all",
        "company",
        "company.research.content",
        "company.research.tab",
        "company.research.content");
    addControl(
        result,
        "@company-news-detail-close",
        "company",
        "company.research.content",
        "sxb.company.news.close",
        "company.research.content");
    addControl(
        result,
        "@company-inspector-trade",
        "company",
        "company.research.content",
        "sxb.workspace:*",
        "company.research.content");
    addControl(
        result,
        "@company-inspector-news",
        "company",
        "company.research.content",
        "company.research.tab",
        "company.research.content");
    addControl(
        result,
        "@porthole-frame-glow",
        "shell",
        "workspace.context.header",
        "sxb.porthole.frame_glow",
        "workspace.context.header");
    addControl(
        result,
        "@porthole-toggle-crosshair",
        "shell",
        "workspace.context.header",
        "sxb.porthole.crosshair",
        "workspace.context.header");
    addControl(
        result,
        "@porthole-toggle-bearing-ticks",
        "shell",
        "workspace.context.header",
        "sxb.porthole.bearing_ticks",
        "workspace.context.header");
    addControl(
        result,
        "@porthole-toggle-reinforced-frame",
        "shell",
        "workspace.context.header",
        "sxb.porthole.reinforced_frame",
        "workspace.context.header");
    addControl(
        result,
        "@porthole-return",
        "shell",
        "workspace.navigation",
        "sxb.workspace:*",
        "workspace.navigation");
    addControl(
        result,
        "sxb.diagnostic.export",
        "diagnostics",
        "diagnostics.runtime",
        "sxb.diagnostic.export",
        "diagnostics.runtime");
    return Collections.unmodifiableMap(result);
  }

  private static List<ControlSpec> prefixes() {
    List<ControlSpec> result = new ArrayList<ControlSpec>();
    result.add(
        controlSpec(
            "sxb.workspace:",
            "shell",
            "workspace.navigation",
            "sxb.workspace:*",
            "workspace.navigation"));
    result.add(
        controlSpec(
            "sxb.chart.period.",
            "chart",
            "chart.viewport",
            "sxb.chart.period.*",
            "chart.viewport"));
    result.add(
        controlSpec(
            "sxb.chart.range.", "chart", "chart.viewport", "sxb.chart.range.*", "chart.viewport"));
    result.add(
        controlSpec(
            "sxb.exit.plan.mode.",
            "overlay",
            "exit_plan.mode",
            "sxb.exit.plan.mode.*",
            "exit_plan.mode"));
    result.add(
        controlSpec(
            "exit-plan-mode-",
            "overlay",
            "exit_plan.mode",
            "sxb.exit.plan.mode.*",
            "exit_plan.mode"));
    result.add(
        controlSpec(
            "position-close-ratio-",
            "trading",
            "position.close",
            "sxb.position.close.ratio.*",
            "position.close"));
    // 退出比例与幅度档位是动态生成的按钮组：前缀契约把具体档位 ID 归一到
    // 同一业务处理器与源字段，运行时新增档位无需再复制整套控件注册表。
    result.add(
        controlSpec(
            "sxb.exit.plan.percent.preset.",
            "overlay",
            "exit_plan.percent",
            "sxb.exit.plan.percent.preset.*",
            "exit_plan.percent"));
    result.add(
        controlSpec(
            "exit-plan-percent-preset-",
            "overlay",
            "exit_plan.percent",
            "sxb.exit.plan.percent.preset.*",
            "exit_plan.percent"));
    result.add(
        controlSpec(
            "exit-plan-ratio-",
            "overlay",
            "exit_plan.ratio",
            "sxb.exit.plan.ratio.*",
            "exit_plan.ratio"));
    result.add(
        controlSpec(
            "sxb.exit.plan.distance.",
            "overlay",
            "exit_plan.distance",
            "sxb.exit.plan.distance.*",
            "exit_plan.distance"));
    result.add(
        controlSpec(
            "exit-plan-distance-",
            "overlay",
            "exit_plan.distance",
            "sxb.exit.plan.distance.*",
            "exit_plan.distance"));
    result.add(
        controlSpec(
            "sxb.cancel:",
            "orders",
            "orders.selected",
            "sxb.cancel:*",
            "orders.selected",
            "orders.rows"));
    result.add(
        controlSpec(
            "sxb.select-market:",
            "market",
            "market.rail.view",
            "sxb.select-market:*",
            "market.rail.view"));
    result.add(
        controlSpec(
            "sxb.select-company-catalog:",
            "company",
            "company.rail.rows",
            "sxb.select-company-catalog:*",
            "company.rail.rows"));
    result.add(
        controlSpec(
            "sxb.test:",
            "diagnostics",
            "diagnostics.runtime",
            "sxb.test:*",
            "diagnostics.runtime"));
    return Collections.unmodifiableList(result);
  }

  private static void addField(
      Map<String, FieldSpec> target,
      String id,
      String surface,
      String source,
      String abi,
      String parser) {
    target.put(id, new FieldSpec(id, surface, source, abi, parser, 0, "SCROLL", null, null));
  }

  private static void addViewportField(
      Map<String, FieldSpec> target,
      String id,
      String surface,
      String source,
      String abi,
      String parser,
      int capacity,
      String policy,
      String total,
      String visible) {
    target.put(
        id, new FieldSpec(id, surface, source, abi, parser, capacity, policy, total, visible));
  }

  private static void addViewportCounter(
      Map<String, FieldSpec> target,
      String id,
      String surface,
      String source,
      String abi,
      String parser) {
    target.put(id, new FieldSpec(id, surface, source, abi, parser, 0, "PAGE", null, null));
  }

  private static void addControl(
      Map<String, ControlSpec> target,
      String id,
      String surface,
      String viewModel,
      String actionId,
      String... changedFields) {
    target.put(id, controlSpec(id, surface, viewModel, actionId, changedFields));
  }

  private static ControlSpec controlSpec(
      String matchPrefix,
      String surface,
      String viewModel,
      String actionId,
      String... changedFields) {
    SourceSpec source = sourceFor(surface);
    String id =
        matchPrefix.startsWith("@") ? matchPrefix.substring(1).replace('-', '.') : matchPrefix;
    return new ControlSpec(
        id,
        matchPrefix,
        surface,
        source.name,
        source.abiField,
        source.parser,
        viewModel,
        actionId,
        Arrays.asList(changedFields));
  }

  private static SourceSpec sourceFor(String surface) {
    if ("market".equals(surface)) {
      return new SourceSpec("RustCommittedSnapshot.market", "snapshot.markets", PARSER_MARKET);
    }
    if ("company".equals(surface)) {
      return new SourceSpec("RustCommittedSnapshot.company", "snapshot.companies", PARSER_COMPANY);
    }
    if ("chart".equals(surface)) {
      return new SourceSpec("RustCommittedSnapshot.chart", "snapshot.priceHistory", PARSER_HISTORY);
    }
    if ("trading".equals(surface)) {
      return new SourceSpec(
          "RustCommittedSnapshot.orderTicket", "snapshot.orderTicket", PARSER_TYPED);
    }
    if ("orders".equals(surface)) {
      return new SourceSpec(
          "RustCommittedSnapshot.account.orders", "snapshot.orders", PARSER_ORDER);
    }
    if ("account".equals(surface)) {
      return new SourceSpec("RustCommittedSnapshot.account", "snapshot.account", PARSER_TYPED);
    }
    if ("risk".equals(surface)) {
      return new SourceSpec("RustCommittedSnapshot.risk", "snapshot.risk", PARSER_RISK);
    }
    if ("diagnostics".equals(surface)) {
      return new SourceSpec("RustCommittedSnapshot.runtime", "snapshot.runtime", PARSER_COMMITTED);
    }
    if ("shell".equals(surface)) {
      return new SourceSpec("RustCommittedSnapshot.runtime", "snapshot.runtime", PARSER_COMMITTED);
    }
    return new SourceSpec("RustCommittedSnapshot.uiState", "viewModel.overlay", PARSER_TYPED);
  }

  /**
   * 把控件契约中的动作表达式解析成精确或前缀匹配项。
   *
   * <p>表达式只允许 {@code exact}、{@code prefix*} 以及用 {@code |} 分隔的多个路由；中间通配符会在
   * 类加载阶段直接拒绝，防止表面匹配成功、实际派发到另一族动作。
   */
  private static List<ActionRoutePattern> parseActionPatterns(String expression) {
    String checked = expression == null ? "" : expression.trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException("production UI control action pattern must not be blank");
    }
    String[] parts = checked.split("\\|", -1);
    List<ActionRoutePattern> parsed = new ArrayList<ActionRoutePattern>(parts.length);
    for (String rawPart : parts) {
      String part = rawPart.trim();
      if (part.isEmpty()) {
        throw new IllegalArgumentException(
            "production UI control action pattern contains an empty alternative: " + expression);
      }
      boolean wildcard = part.endsWith("*");
      String value = wildcard ? part.substring(0, part.length() - 1) : part;
      if (value.isEmpty() || value.indexOf('*') >= 0) {
        throw new IllegalArgumentException(
            "production UI control action wildcard must be a single trailing '*': " + part);
      }
      parsed.add(new ActionRoutePattern(value, wildcard));
    }
    return Collections.unmodifiableList(parsed);
  }

  /** 单次收集作用域；关闭后清除线程局部 collector，不泄漏到下一次场景或战役。 */
  public static final class Scope implements AutoCloseable {
    private boolean closed;

    @Override
    public void close() {
      if (closed) {
        return;
      }
      closed = true;
      ACTIVE_COLLECTOR.remove();
    }
  }

  private static final class FieldSpec {
    final String id;
    final String surface;
    final String source;
    final String abiField;
    final String parser;
    final int capacity;
    final String overflowPolicy;
    final String totalField;
    final String visibleField;

    FieldSpec(
        String id,
        String surface,
        String source,
        String abiField,
        String parser,
        int capacity,
        String overflowPolicy,
        String totalField,
        String visibleField) {
      this.id = id;
      this.surface = surface;
      this.source = source;
      this.abiField = abiField;
      this.parser = parser;
      this.capacity = capacity;
      this.overflowPolicy = overflowPolicy;
      this.totalField = totalField;
      this.visibleField = visibleField;
    }
  }

  private static final class ControlSpec {
    final String id;
    final String matchPrefix;
    final String surface;
    final String source;
    final String abiField;
    final String parser;
    final String viewModelField;
    final String actionId;
    final List<String> changedFields;
    final List<ActionRoutePattern> actionPatterns;

    ControlSpec(
        String id,
        String matchPrefix,
        String surface,
        String source,
        String abiField,
        String parser,
        String viewModelField,
        String actionId,
        List<String> changedFields) {
      this.id = id;
      this.matchPrefix = matchPrefix;
      this.surface = surface;
      this.source = source;
      this.abiField = abiField;
      this.parser = parser;
      this.viewModelField = viewModelField;
      this.actionId = actionId;
      this.changedFields = changedFields;
      this.actionPatterns = parseActionPatterns(actionId);
    }

    boolean handlesAction(String concreteActionId) {
      for (ActionRoutePattern pattern : actionPatterns) {
        if (pattern.matches(concreteActionId)) {
          return true;
        }
      }
      return false;
    }
  }

  private static final class ActionRoutePattern {
    final String value;
    final boolean prefix;

    ActionRoutePattern(String value, boolean prefix) {
      this.value = value;
      this.prefix = prefix;
    }

    boolean matches(String actionId) {
      return prefix ? actionId.startsWith(value) : actionId.equals(value);
    }
  }

  private static final class SourceSpec {
    final String name;
    final String abiField;
    final String parser;

    SourceSpec(String name, String abiField, String parser) {
      this.name = name;
      this.abiField = abiField;
      this.parser = parser;
    }
  }
}
