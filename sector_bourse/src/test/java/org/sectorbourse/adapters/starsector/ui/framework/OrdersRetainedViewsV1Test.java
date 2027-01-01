/*
 * 测试职责：锁定订单主面板的双舷窗、搜索节点原地更新与检查器动作树的生产 retained 契约。
 * 边界：只构造离线节点与内容，不读取游戏、存档或真实资金。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.UiDataChainCollectorV1;

class OrdersRetainedViewsV1Test {
  @Test
  void dashboardExposesTwoPortholesAndKeepsSearchNodeAcrossInPlaceUpdate() {
    OrdersDashboardViewV1 view = new OrdersDashboardViewV1(1512, 948, dashboardContent("7", 7));
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(1512f, 948f), context);
    root.paint(context);

    assertEquals(2, view.portholeBoundsList().size());
    // 整页背板的外沿、压暗/受光倒角、暗槽和面层都避让两处矩形安全带；两张子面板的同一组五层
    // 也各自保留圆角舷窗内孔，不能退回单层底板、圆角外框或让新增层盖住透明孔。
    assertEquals(0, context.roundedHoleFills().size());
    assertEquals(5, context.chamferedRectHoleFills().size());
    assertEquals(10, context.chamferedRoundedHoleFills().size());
    assertTrue(
        context.chamferedFillBounds().stream()
                .filter(rect -> rect.width() <= 60f && rect.height() <= 30f)
                .count()
            >= 3L,
        "small status and type chips must use the shared chamfered component surface");
    for (UiRect hole : view.portholeBoundsList()) {
      assertTrue(hole.isPositive());
      assertTrue(hole.x() >= 0f && hole.y() >= 0f);
      assertTrue(hole.right() <= 1512f && hole.bottom() <= 948f);
    }
    TradingTextFieldV1 search = view.searchField();
    assertTrue(view.updateContent(dashboardContent("8", 7)));
    assertSame(search, view.searchField());
    UiFrameworkTestSupport.RecordingRenderContext updated = context();
    root.layout(UiRect.viewport(1512f, 948f), updated);
    root.paint(updated);
    assertEquals(2, view.portholeBoundsList().size());
  }

  @Test
  void orderCardBodyRoutesPointerSelectionThroughFixtureSink() {
    List<String> emitted = new ArrayList<String>();
    OrdersDashboardViewV1 view =
        new OrdersDashboardViewV1(1512, 948, OrdersFixtureContentV1.dashboard(false, emitted::add));
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(1512f, 948f), context);
    root.paint(context);
    UiNode cards = nodeBySimpleName(view, "CardsBody");
    assertTrue(cards != null && cards.bounds().isPositive());
    float x = cards.bounds().x() + 12f;
    float y = cards.bounds().y() + 12f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(x, y, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(x, y, 0)));
    assertEquals(Collections.singletonList("sxb.order.select.preview-order-0"), emitted);
  }

  @Test
  void inspectorKeepsBothActionsInsideViewportAndRegistersProductionContracts() {
    OrdersInspectorViewV1 inspector = new OrdersInspectorViewV1(400, 1016, inspectorContent());
    UiRoot root = new UiRoot(inspector);
    UiFrameworkTestSupport.RecordingRenderContext context = context();
    root.layout(UiRect.viewport(400f, 1016f), context);
    root.paint(context);

    assertEquals(2, inspector.focusTargets().size());
    for (UiNode target : inspector.focusTargets()) {
      assertTrue(target.bounds().isPositive());
      assertTrue(target.bounds().x() >= 0f && target.bounds().right() <= 400f);
      assertTrue(target.bounds().bottom() <= 1016f);
    }
    UiDataChainCollectorV1 collector = new UiDataChainCollectorV1();
    UiProductionDataChainV1.Scope scope = UiProductionDataChainV1.collect(collector);
    try {
      new OrdersDashboardViewV1(1512, 948, dashboardContent("7", 7));
      new OrdersInspectorViewV1(400, 1016, inspectorContent());
    } finally {
      scope.close();
    }
    assertTrue(collector.conflicts().isEmpty());
    assertTrue(
        collector.inventory().validate().passed(), collector.inventory().validate().summary());
  }

  @Test
  void fixtureOrdersRouteEveryEnabledActionThroughTheSharedSink() {
    List<String> actual = new ArrayList<String>();
    OrdersDashboardContentV1 dashboard = OrdersFixtureContentV1.dashboard(false, actual::add);
    List<String> expected = new ArrayList<String>();
    for (OrdersDashboardContentV1.ActionV1 tab : dashboard.viewTabs()) {
      if (tab.enabled()) {
        tab.activation().run();
        expected.add("sxb.orders.history.toggle");
      }
    }
    for (OrdersDashboardContentV1.ActionV1 filter : dashboard.filters()) {
      if (filter.enabled()) {
        filter.activation().run();
        expected.add("sxb.orders.filter." + filter.id().substring("orders-filter-".length()));
      }
    }
    dashboard.recentAction().activation().run();
    expected.add("sxb.orders.sort.recent");
    dashboard.search().listener().changed("天工");
    dashboard.search().listener().submitted("天工");
    expected.add("sxb.orders.search.apply");
    expected.add("sxb.orders.search.apply");
    for (OrdersDashboardContentV1.OrderCardV1 card : dashboard.cards()) {
      card.select();
      expected.add("sxb.order.select." + card.orderId());
    }

    OrdersInspectorContentV1 inspector = OrdersFixtureContentV1.inspector(false, actual::add);
    inspector.actions().primary().activation().run();
    expected.add("sxb.cancel:preview-order-0");
    inspector.actions().secondary().activation().run();
    expected.add("sxb.orders.view_company:CMG");

    assertEquals(expected, actual);
    for (String action : actual) {
      assertTrue(
          UiProductionDataChainV1.handlesAction(action),
          "fixture emitted an unregistered action: " + action);
    }
  }

  private static UiFrameworkTestSupport.RecordingRenderContext context() {
    return new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
  }

  private static UiNode nodeBySimpleName(UiNode root, String simpleName) {
    if (root.getClass().getSimpleName().equals(simpleName)) {
      return root;
    }
    if (root instanceof UiContainer) {
      for (UiNode child : ((UiContainer) root).children()) {
        UiNode match = nodeBySimpleName(child, simpleName);
        if (match != null) {
          return match;
        }
      }
    }
    return null;
  }

  private static OrdersDashboardContentV1 dashboardContent(String countLabel, int cardCount) {
    List<OrdersDashboardContentV1.MetricV1> metrics =
        Arrays.asList(
            new OrdersDashboardContentV1.MetricV1(
                "活动委托", countLabel + " 笔", "可撤 5 笔", OrdersDashboardContentV1.ToneV1.TEXT),
            new OrdersDashboardContentV1.MetricV1(
                "冻结资金", "12.45K cr", "订单预占", OrdersDashboardContentV1.ToneV1.TEXT),
            new OrdersDashboardContentV1.MetricV1(
                "今日成交", "4 笔", "成交额 8.64K", OrdersDashboardContentV1.ToneV1.TEXT),
            new OrdersDashboardContentV1.MetricV1(
                "需要关注", "1 笔", "价格触发", OrdersDashboardContentV1.ToneV1.WARNING));
    List<OrdersDashboardContentV1.ActionV1> tabs =
        Arrays.asList(
            action("orders-tab-active", "活动", true, true, () -> {}),
            action("orders-tab-history", "历史", true, false, () -> {}));
    List<OrdersDashboardContentV1.ActionV1> filters =
        Arrays.asList(
            action("orders-filter-all", "全部 7", true, true, () -> {}),
            action("orders-filter-cancellable", "可撤 5", true, false, () -> {}));
    List<OrdersDashboardContentV1.OrderCardV1> cards =
        new ArrayList<OrdersDashboardContentV1.OrderCardV1>();
    for (int index = 0; index < cardCount; index++) {
      cards.add(card(index));
    }
    OrdersDashboardContentV1.ExecutionV1 execution =
        new OrdersDashboardContentV1.ExecutionV1(
            "分批执行",
            "天工集团 · 剩余 60 / 100 股",
            "今日上限 20 股",
            Arrays.asList(
                new OrdersDashboardContentV1.TimelinePointV1(
                    "03-24", "已成交 20", OrdersDashboardContentV1.ToneV1.SUCCESS),
                new OrdersDashboardContentV1.TimelinePointV1(
                    "03-25", "已成交 20", OrdersDashboardContentV1.ToneV1.SUCCESS)),
            0.4f,
            "已执行 40%");
    return new OrdersDashboardContentV1(
        false,
        metrics,
        tabs,
        filters,
        new OrdersDashboardContentV1.SearchV1(
            "orders-search",
            "天工",
            "搜索公司 / 类型",
            true,
            false,
            new OrdersDashboardContentV1.SearchListenerV1() {
              @Override
              public void changed(String value) {}

              @Override
              public void submitted(String value) {}

              @Override
              public void cancelled() {}
            }),
        action("orders-sort-recent", "最近", true, false, () -> {}),
        "活动委托",
        countLabel,
        "悬停查看详情",
        cards,
        execution,
        "没有符合当前筛选的活动委托。");
  }

  private static OrdersDashboardContentV1.OrderCardV1 card(int index) {
    return new OrdersDashboardContentV1.OrderCardV1(
        "order-" + index,
        index % 2 == 0 ? "买入" : "卖出",
        index % 2 == 0
            ? OrdersDashboardContentV1.ToneV1.POSITIVE
            : OrdersDashboardContentV1.ToneV1.NEGATIVE,
        "天工集团",
        0xff125d86,
        "限价",
        "40 / 100",
        "91.20",
        "活动中",
        OrdersDashboardContentV1.ToneV1.ACCENT,
        0.4f,
        OrdersDashboardContentV1.ToneV1.POSITIVE,
        "分批",
        "冻结 3.65K",
        index == 0,
        new OrdersDashboardContentV1.TooltipV1(
            "天工集团 · 限价买入", "40 / 100 股", "价格 91.20 · GTC", "冻结 3.65K", "剩余 60 股"),
        () -> {});
  }

  private static OrdersInspectorContentV1 inspectorContent() {
    List<OrdersInspectorContentV1.KeyValueV1> fields =
        Arrays.asList(
            kv("委托价", "91.20"),
            kv("有效期", "GTC"),
            kv("冻结", "3.65K cr"),
            kv("预计费用", "1.82 cr"),
            kv("委托数量", "100 股"),
            kv("剩余数量", "60 股"));
    OrdersInspectorContentV1.DetailsV1 details =
        new OrdersInspectorContentV1.DetailsV1(
            "委托详情",
            "活动中",
            OrdersDashboardContentV1.ToneV1.ACCENT,
            "天工集团",
            0xff125d86,
            "买入",
            OrdersDashboardContentV1.ToneV1.POSITIVE,
            "限价",
            "40 / 100 已成交",
            "60 剩余",
            0.4f,
            fields);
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
                kv("可用保证金", "124.00K cr"),
                kv("今日剩余额度", "20 股"),
                kv("风险检查", "通过"),
                kv("冻结资金", "3.65K cr"),
                kv("预计费用", "1.82 cr")),
            3);
    OrdersInspectorContentV1.SlicesV1 slices =
        new OrdersInspectorContentV1.SlicesV1(
            "切片记录",
            Collections.singletonList(
                new OrdersInspectorContentV1.SliceRowV1(
                    "03-25", "20 股", "91.18", "已成交", OrdersDashboardContentV1.ToneV1.SUCCESS)));
    OrdersInspectorContentV1.ActionsV1 actions =
        new OrdersInspectorContentV1.ActionsV1(
            action("cancel-selected-order", "撤单", true, false, () -> {}),
            action("view-selected-order-company", "查看公司", true, false, () -> {}));
    return new OrdersInspectorContentV1(
        false, details, path, constraints, slices, actions, "选择一笔活动委托查看详情。");
  }

  private static OrdersDashboardContentV1.ActionV1 action(
      String id, String label, boolean enabled, boolean selected, Runnable activation) {
    return new OrdersDashboardContentV1.ActionV1(
        id, label, enabled, selected, OrdersDashboardContentV1.ToneV1.MUTED, activation);
  }

  private static OrdersInspectorContentV1.KeyValueV1 kv(String label, String value) {
    return new OrdersInspectorContentV1.KeyValueV1(
        label, value, OrdersDashboardContentV1.ToneV1.TEXT);
  }
}
