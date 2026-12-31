/*
 * 职责：为订单主工作区和检查器提供唯一一份确定性夹具 Content。
 * 数据流：生产 retained 证据场景与离线预览直接消费同一内容模型；所有按钮、搜索和委托卡动作只通过调用方动作出口路由。
 * 边界：只提供固定展示样本，不读取游戏、运行时或正式存档；预览传入空出口，生产证据场景传入真实动作记录器。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.sectorbourse.adapters.starsector.ui.framework.OrdersDashboardContentV1.ActionV1;
import org.sectorbourse.adapters.starsector.ui.framework.OrdersDashboardContentV1.ToneV1;
import org.sectorbourse.ui.CompanyNameColorV1;

/** 订单页生产 retained 视图的预览内容样本。 */
public final class OrdersFixtureContentV1 {
  private static final int ACCENT_SEED = 0xff45a1d2;
  private static final int PURPLE_SEED = 0xff9c6bd6;
  private static final int TEAL_SEED = 0xff42a6b4;
  private static final int ORANGE_SEED = 0xffc07a32;
  private static final int BROWN_SEED = 0xffa16a38;

  private OrdersFixtureContentV1() {}

  public static OrdersDashboardContentV1 dashboard(boolean history, Consumer<String> actionSink) {
    Consumer<String> actions = Objects.requireNonNull(actionSink, "actionSink");
    List<OrdersDashboardContentV1.MetricV1> metrics =
        history
            ? Arrays.asList(
                metric("历史委托", "126 笔", "只读", ToneV1.TEXT),
                metric("已完成", "4 笔", "已结算", ToneV1.TEXT),
                metric("已撤销", "2 笔", "已释放", ToneV1.TEXT),
                metric("已过期", "1 笔", "已过期", ToneV1.WARNING))
            : Arrays.asList(
                metric("活动委托", "7 笔", "可撤 5 笔", ToneV1.TEXT),
                metric("冻结资金", "12.45K cr", "订单预占", ToneV1.TEXT),
                metric("今日成交", "4 笔", "成交额 8.64K", ToneV1.TEXT),
                metric("需要关注", "1 笔", "价格触发", ToneV1.WARNING));

    List<ActionV1> tabs =
        Arrays.asList(
            action(
                "orders-tab-active",
                "活动",
                true,
                !history,
                ToneV1.MUTED,
                () -> actions.accept("sxb.orders.history.toggle")),
            action(
                "orders-tab-history",
                "历史",
                true,
                history,
                ToneV1.MUTED,
                () -> actions.accept("sxb.orders.history.toggle")));
    List<ActionV1> filters = new ArrayList<ActionV1>();
    if (history) {
      filters.add(filter("all", "全部 126", true, ToneV1.ACCENT, actions));
      filters.add(filter("completed", "已成交 4", false, ToneV1.MUTED, actions));
      filters.add(filter("cancelled", "已撤销 2", false, ToneV1.MUTED, actions));
      filters.add(filter("expired", "已过期 1", false, ToneV1.MUTED, actions));
    } else {
      filters.add(filter("all", "全部 7", true, ToneV1.ACCENT, actions));
      filters.add(filter("cancellable", "可撤 5", false, ToneV1.MUTED, actions));
      filters.add(filter("batched", "分批 4", false, ToneV1.MUTED, actions));
      filters.add(filter("pending_trigger", "待触发 3", false, ToneV1.MUTED, actions));
      filters.add(filter("attention", "异常 1", false, ToneV1.MUTED, actions));
    }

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
                actions.accept("sxb.orders.search.apply");
              }

              @Override
              public void submitted(String value) {
                actions.accept("sxb.orders.search.apply");
              }

              @Override
              public void cancelled() {
                // 取消只结束输入焦点，不把半截查询提交成新筛选。
              }
            });
    ActionV1 recent =
        action(
            "orders-sort-recent",
            "最近",
            true,
            false,
            ToneV1.MUTED,
            () -> actions.accept("sxb.orders.sort.recent"));
    List<OrdersDashboardContentV1.OrderCardV1> cards =
        history ? historyCards(actions) : activeCards(actions);
    OrdersDashboardContentV1.ExecutionV1 execution =
        history
            ? null
            : new OrdersDashboardContentV1.ExecutionV1(
                "分批执行",
                "天工集团 · 剩余 60 / 100 股",
                "今日上限 20 股",
                Arrays.asList(
                    timeline("03-24", "已成交 20", ToneV1.SUCCESS),
                    timeline("03-25", "已成交 20", ToneV1.SUCCESS),
                    timeline("03-26", "今日 20", ToneV1.ACCENT),
                    timeline("03-27", "待执行 20", ToneV1.WARNING),
                    timeline("03-28", "待执行 20", ToneV1.WARNING)),
                0.4f,
                "已执行 40%");
    return new OrdersDashboardContentV1(
        history,
        metrics,
        tabs,
        filters,
        search,
        recent,
        history ? "历史委托" : "活动委托",
        history ? "126" : "7",
        history ? "只读" : "悬停查看详情",
        cards,
        execution,
        history ? "没有符合当前筛选的历史委托。" : "没有符合当前筛选的活动委托。");
  }

  public static OrdersInspectorContentV1 inspector(boolean history, Consumer<String> actionSink) {
    Consumer<String> emit = Objects.requireNonNull(actionSink, "actionSink");
    int accent = previewNameColor(ACCENT_SEED);
    OrdersInspectorContentV1.DetailsV1 details =
        new OrdersInspectorContentV1.DetailsV1(
            "委托详情",
            history ? "已成交" : "活动中",
            history ? ToneV1.SUCCESS : ToneV1.ACCENT,
            "天工集团",
            accent,
            "买入",
            ToneV1.POSITIVE,
            "限价",
            history ? "40 / 40 已成交" : "40 / 100 已成交",
            history ? "0 剩余" : "60 剩余",
            history ? 1f : 0.4f,
            Arrays.asList(
                kv("限价", "91.20", ToneV1.TEXT),
                kv("有效期", "GTC", ToneV1.TEXT),
                kv("冻结", "3.65K", ToneV1.TEXT),
                kv("预计费用", "1.82", ToneV1.TEXT),
                kv("今日上限", "20 股", ToneV1.TEXT),
                kv("剩余批次", "3 批", ToneV1.TEXT)));
    OrdersInspectorContentV1.PricePathV1 path =
        new OrdersInspectorContentV1.PricePathV1(
            "价格路径",
            "限价 91.20",
            Arrays.asList(
                84.8f, 85.6f, 86.1f, 87.2f, 86.6f, 88.4f, 88f, 89.6f, 88.9f, 89.8f, 89.2f, 89.6f),
            91.2f,
            true,
            "现价",
            "89.60",
            "距限价 -1.60");
    OrdersInspectorContentV1.ConstraintsV1 constraints =
        history
            ? new OrdersInspectorContentV1.ConstraintsV1(
                "成交结果",
                Arrays.asList(
                    kv("成交数量", "40 sh", ToneV1.TEXT),
                    kv("成交均价", "91.20", ToneV1.TEXT),
                    kv("成交金额", "3.65K cr", ToneV1.TEXT),
                    kv("预计费用", "1.82 cr", ToneV1.TEXT),
                    kv("终态", "已成交", ToneV1.SUCCESS)),
                -1)
            : new OrdersInspectorContentV1.ConstraintsV1(
                "执行约束",
                Arrays.asList(
                    kv("可用保证金", "124.00K cr", ToneV1.TEXT),
                    kv("今日剩余额度", "20 股", ToneV1.TEXT),
                    kv("风险检查", "通过", ToneV1.SUCCESS),
                    kv("冻结资金", "3.65K cr", ToneV1.TEXT),
                    kv("预计费用", "1.82 cr", ToneV1.TEXT)),
                3);
    OrdersInspectorContentV1.SlicesV1 slices =
        new OrdersInspectorContentV1.SlicesV1(
            "切片记录",
            history
                ? Arrays.asList(
                    slice("03-25", "20 股", "91.18", "已成交", ToneV1.SUCCESS),
                    slice("03-24", "20 股", "91.20", "已成交", ToneV1.SUCCESS))
                : Arrays.asList(
                    slice("03-25", "20 股", "91.18", "已成交", ToneV1.SUCCESS),
                    slice("03-24", "20 股", "91.20", "已成交", ToneV1.SUCCESS),
                    slice("03-26", "20 股", "91.20", "待执行", ToneV1.WARNING),
                    slice("03-27", "20 股", "91.20", "待执行", ToneV1.WARNING)));
    OrdersInspectorContentV1.ActionsV1 actions =
        new OrdersInspectorContentV1.ActionsV1(
            action(
                "cancel-selected-order",
                history ? "只读" : "撤单",
                !history,
                false,
                history ? ToneV1.MUTED : ToneV1.NEGATIVE,
                () -> emit.accept("sxb.cancel:preview-order-0")),
            action(
                "view-selected-order-company",
                "查看公司",
                true,
                false,
                ToneV1.ACCENT,
                () -> emit.accept("sxb.orders.view_company:CMG")));
    return new OrdersInspectorContentV1(
        history,
        details,
        path,
        constraints,
        slices,
        actions,
        history ? "选择一笔历史委托查看详情。" : "选择一笔活动委托查看详情。");
  }

  private static List<OrdersDashboardContentV1.OrderCardV1> activeCards(Consumer<String> actions) {
    String[][] rows = {
      {"买入", "天工集团", "限价", "40 / 100", "91.20", "活动中", "分批 2/5", "冻结 3.65K · 费 1.82"},
      {"卖出", "哈尔登民生集团", "止损", "25 / 25", "74.80", "待触发", "基础止损", "预计 1.87K · 费 0.93"},
      {"买入", "奥雷利安工业集团", "市价", "10 / 40", "市价", "活动中", "分批 1/4", "预占 6.38K"},
      {"卖出", "远洋系统集团", "限价", "75 / 75", "68.40", "部分成交", "当日有效", "成交 5.13K"},
      {"买入", "子午线金属集团", "限价", "18 / 18", "83.10", "活动中", "GTC", "冻结 1.50K"},
      {"卖出", "科尔文材料集团", "限价", "12 / 60", "94.00", "活动中", "分批 1/5", "成交 1.13K"},
      {"买入", "晶格材料集团", "限价", "20 / 60", "100.00", "活动中", "分批 2/3", "冻结 2.00K"}
    };
    return cards(rows, actions);
  }

  private static List<OrdersDashboardContentV1.OrderCardV1> historyCards(Consumer<String> actions) {
    String[][] rows = {
      {"买入", "天工集团", "限价", "40 / 40", "91.20", "已成交", "分批 5/5", "成交额 3.65K"},
      {"卖出", "哈尔登民生集团", "止损", "25 / 25", "74.80", "已撤销", "基础止损", "撤回 1.87K"},
      {"买入", "奥雷利安工业集团", "市价", "10 / 10", "市价", "已成交", "当日有效", "成交额 15.96K"},
      {"卖出", "远洋系统集团", "限价", "75 / 75", "68.40", "已成交", "GTC", "成交额 5.13K"},
      {"买入", "子午线金属集团", "限价", "18 / 18", "83.10", "已过期", "GTC", "未成交 1.50K"},
      {"卖出", "科尔文材料集团", "限价", "12 / 60", "94.00", "已撤销", "分批 1/5", "已成交 1.13K"},
      {"买入", "晶格材料集团", "限价", "20 / 60", "100.00", "已成交", "分批 2/3", "成交额 2.00K"},
      {"卖出", "圣化金属合作社", "止损", "15 / 15", "112.50", "已过期", "基础止损", "未成交 1.69K"}
    };
    return cards(rows, actions);
  }

  private static List<OrdersDashboardContentV1.OrderCardV1> cards(
      String[][] rows, Consumer<String> actions) {
    int[] colors = {
      previewNameColor(ACCENT_SEED),
      previewNameColor(PURPLE_SEED),
      previewNameColor(TEAL_SEED),
      previewNameColor(ORANGE_SEED),
      previewNameColor(BROWN_SEED),
      previewNameColor(TEAL_SEED),
      previewNameColor(ACCENT_SEED),
      previewNameColor(TEAL_SEED)
    };
    List<OrdersDashboardContentV1.OrderCardV1> cards =
        new ArrayList<OrdersDashboardContentV1.OrderCardV1>(rows.length);
    for (int index = 0; index < rows.length; index++) {
      String[] row = rows[index];
      boolean buy = "买入".equals(row[0]);
      ToneV1 sideTone = buy ? ToneV1.POSITIVE : ToneV1.NEGATIVE;
      ToneV1 statusTone = statusTone(row[5]);
      float progress = parseFilled(row[3]);
      String title = row[1] + " · " + row[2] + row[0];
      OrdersDashboardContentV1.TooltipV1 tooltip =
          new OrdersDashboardContentV1.TooltipV1(
              title, row[3] + " 股", "价格 " + row[4] + " · GTC · 自动分批", row[7], "今日上限 20 股 · 剩余 3 批");
      String orderId = "preview-order-" + index;
      cards.add(
          new OrdersDashboardContentV1.OrderCardV1(
              orderId,
              row[0],
              sideTone,
              row[1],
              colors[index % colors.length],
              row[2],
              row[3],
              row[4],
              row[5],
              statusTone,
              progress,
              sideTone,
              row[6],
              row[7],
              index == 0,
              tooltip,
              () -> actions.accept("sxb.order.select." + orderId)));
    }
    return cards;
  }

  private static ActionV1 filter(
      String filterId, String label, boolean selected, ToneV1 tone, Consumer<String> actions) {
    return action(
        "orders-filter-" + filterId,
        label,
        true,
        selected,
        tone,
        () -> actions.accept("sxb.orders.filter." + filterId));
  }

  private static ToneV1 statusTone(String status) {
    if (status.contains("撤")) {
      return ToneV1.MUTED;
    }
    if (status.contains("过期")) {
      return ToneV1.WARNING;
    }
    if (status.contains("成交") || status.contains("部分")) {
      return ToneV1.SUCCESS;
    }
    if (status.contains("待")) {
      return ToneV1.WARNING;
    }
    return ToneV1.ACCENT;
  }

  private static int previewNameColor(int seedArgb) {
    return CompanyNameColorV1.normalizeRuntimeColor(seedArgb, UiTheme.defaults().colors().text());
  }

  private static float parseFilled(String progress) {
    String[] parts = progress.split("/");
    if (parts.length != 2) {
      return 0f;
    }
    try {
      float filled = Float.parseFloat(parts[0].trim());
      float total = Float.parseFloat(parts[1].trim());
      return total <= 0f ? 0f : Math.max(0f, Math.min(1f, filled / total));
    } catch (NumberFormatException ignored) {
      return 0f;
    }
  }

  private static OrdersDashboardContentV1.MetricV1 metric(
      String label, String value, String baseline, ToneV1 tone) {
    return new OrdersDashboardContentV1.MetricV1(label, value, baseline, tone);
  }

  private static ActionV1 action(
      String id, String label, boolean enabled, boolean selected, ToneV1 tone, Runnable callback) {
    return new ActionV1(id, label, enabled, selected, tone, callback);
  }

  private static OrdersDashboardContentV1.TimelinePointV1 timeline(
      String day, String state, ToneV1 tone) {
    return new OrdersDashboardContentV1.TimelinePointV1(day, state, tone);
  }

  private static OrdersInspectorContentV1.KeyValueV1 kv(String label, String value, ToneV1 tone) {
    return new OrdersInspectorContentV1.KeyValueV1(label, value, tone);
  }

  private static OrdersInspectorContentV1.SliceRowV1 slice(
      String date, String quantity, String price, String status, ToneV1 tone) {
    return new OrdersInspectorContentV1.SliceRowV1(date, quantity, price, status, tone);
  }
}
