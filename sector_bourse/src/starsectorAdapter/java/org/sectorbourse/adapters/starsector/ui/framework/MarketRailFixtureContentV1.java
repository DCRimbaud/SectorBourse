/*
 * 职责：为生产证据场景和离线预览提供唯一一份 MarketRailContentV1 夹具构造器。
 * 数据流：固定公司目录样本、分组/控制显示状态与文案翻译函数输出共享 MarketRailContentV1。
 * 不变量：不复制 View、布局或命中逻辑；所有动作通过同一 Consumer 出口登记/路由，文案在构造时只翻译一次。
 * 边界：只描述示意数据，不读取运行时快照或存档；真实 Presenter 仍用共享 buildMarketRail 构造生产内容。
 * 失败语义：非正高度或非法动作出口由共享视图/对象在构造期拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;

/** 自选/行情左轨的唯一共享夹具；离线与生产证据只改变状态参数，不另写 Content 逻辑。 */
public final class MarketRailFixtureContentV1 {
  private static final String[] NAMES = {
    "晶格材料集团",
    "圣化金属合作社",
    "德拉孔舰队系统",
    "科尔文材料集团",
    "奥雷利安工业集团",
    "哈尔登民生集团",
    "三相基因集团",
    "速子矢量集团",
    "远洋系统集团",
    "德墨忒尔农业集团",
    "子午线金属集团",
    "萨耳珀东工业集团",
    "辛达安达拉达动力",
    "普拉克斯民生供应集团",
    "天佑丰收信托",
    "自由农户合作社",
    "边疆材料集团",
    "轨道工厂制造公司",
    "深锚资源系统",
    "天工集团",
    "流光工坊集团",
    "诺维斯民生集团",
    "钯金材料集团",
    "维拉工业集团"
  };
  private static final String[] TICKERS = {
    "LMG", "SMT", "DFS", "CMG", "AIG",
    "HPG", "TRI", "TVS", "PDY", "DMT",
    "MMD", "SAR", "AFP", "PCS", "PRV",
    "FAC", "FMT", "OFM", "NAI", "CFG",
    "LAG", "NPG", "PMG", "VEI"
  };
  private static final String[] FACTIONS = {
    "天工联合", "卢德教会", "辛达强权", "霸主", "霸主",
    "霸主", "速子科技", "速子科技", "速子科技", "英仙座联盟",
    "英仙座联盟", "英仙座联盟", "辛达强权", "辛达强权", "卢德教会",
    "独立", "独立", "独立", "第九战斗群", "天工联合",
    "天工联合", "人类帝国", "人类帝国", "人类帝国"
  };
  private static final String[] PRICES = {
    "1692.00", "1143.00", "1411.50", "1367.70", "1596.00",
    "1122.00", "1329.00", "1236.00", "880.50", "948.00",
    "1186.50", "1537.50", "1264.50", "834.00", "1041.00",
    "717.00", "1068.00", "1479.00", "1026.00", "1444.50",
    "879.00", "936.00", "1113.00", "1255.50"
  };
  private static final String[] WEEK_CHANGES = {
    "+4.80%", "+3.60%", "+2.90%", "+1.20%", "+0.50%",
    "+0.30%", "+0.20%", "+0.10%", "-0.10%", "-0.20%",
    "-0.30%", "-0.40%", "-0.60%", "-0.70%", "-0.80%",
    "-0.90%", "-1.10%", "-1.30%", "-1.60%", "-2.10%",
    "-2.20%", "-2.30%", "-2.40%", "-2.50%"
  };

  private MarketRailFixtureContentV1() {}

  /**
   * 构造一份自选/行情左轨夹具。
   *
   * @param height 左轨逻辑高度，用于决定当前可容纳行数
   * @param grouped 是否按势力分组排序
   * @param controlsVisible 是否显示排序与分组控制行
   * @param rowsVisible 是否显示公司行；否则呈现空自选状态
   * @param selectedName 未翻译的规范公司名，用于标记唯一选中行
   * @param copy 展示文案翻译函数；生产证据传恒等函数，预览传英语词表
   * @param actionSink 稳定动作出口；预览可传空操作，生产证据记录动作 ID
   */
  public static MarketRailContentV1 create(
      int height,
      boolean grouped,
      boolean controlsVisible,
      boolean rowsVisible,
      String selectedName,
      Function<String, String> copy,
      Consumer<String> actionSink) {
    Objects.requireNonNull(copy, "copy");
    Objects.requireNonNull(actionSink, "actionSink");
    List<MarketRailContentV1.ActionV1> tabs =
        Arrays.asList(
            action("sxb.asset.filter.WATCHLIST", "自选", true, !rowsVisible, false, copy, actionSink),
            action("sxb.asset.filter.STOCKS", "股票", true, rowsVisible, false, copy, actionSink),
            action("sxb.asset.filter.POSITIONS", "持仓", true, false, false, copy, actionSink));
    List<MarketRailContentV1.ActionV1> controls = new ArrayList<MarketRailContentV1.ActionV1>();
    if (controlsVisible) {
      controls.add(action("sxb.market.sort.change", "涨跌", true, true, false, copy, actionSink));
      controls.add(
          action("sxb.market.sort.market_cap", "市值", true, false, false, copy, actionSink));
      controls.add(
          action("sxb.market.group.faction", "势力", true, grouped, false, copy, actionSink));
      controls.add(
          action("sxb.market.period.cycle", "周涨跌 >", true, false, false, copy, actionSink));
    }
    int capacity =
        Math.min(NAMES.length, MarketRailViewV1.rowCapacity(Math.max(1, height), controlsVisible));
    List<Integer> order = new ArrayList<Integer>(NAMES.length);
    for (int index = 0; index < NAMES.length; index++) {
      order.add(Integer.valueOf(index));
    }
    if (grouped) {
      order.sort(
          Comparator.comparing((Integer index) -> FACTIONS[index.intValue()])
              .thenComparing(index -> NAMES[index.intValue()]));
    }
    String expectedSelected = selectedName == null ? "" : selectedName.trim();
    List<MarketRailContentV1.RowV1> rows =
        new ArrayList<MarketRailContentV1.RowV1>(rowsVisible ? capacity : 0);
    for (int position = 0; rowsVisible && position < capacity; position++) {
      int source = order.get(position).intValue();
      String instrumentId = "market-row-" + source;
      String rawName = NAMES[source];
      String change = WEEK_CHANGES[source];
      int nameColor =
          PlayerFactionColorPresetV1.values()[source % PlayerFactionColorPresetV1.values().length]
              .displayArgb();
      rows.add(
          new MarketRailContentV1.RowV1(
              instrumentId,
              copy.apply(rawName),
              copy.apply(PRICES[source]),
              copy.apply(FACTIONS[source] + " · " + TICKERS[source]),
              copy.apply(change),
              change.startsWith("-")
                  ? MarketRailContentV1.ToneV1.NEGATIVE
                  : MarketRailContentV1.ToneV1.POSITIVE,
              copy.apply("股票"),
              MarketRailContentV1.ToneV1.ACCENT,
              rawName.equals(expectedSelected),
              rawName.equals("科尔文材料集团") || rawName.equals("三相基因集团"),
              nameColor,
              () -> actionSink.accept("sxb.select-market:" + instrumentId),
              () -> actionSink.accept("sxb.watchlist.toggle:" + instrumentId)));
    }
    RailScrollV1 scroll =
        !rowsVisible || rows.size() >= NAMES.length
            ? null
            : new RailScrollV1(
                0,
                rows.size(),
                NAMES.length,
                ignored -> actionSink.accept("sxb.market.scroll-rows"));
    return TradingWorkstationProductionSceneV1.buildMarketRail(
        copy.apply("自选行情"),
        rowsVisible ? Integer.toString(NAMES.length) : "0",
        copy.apply("公司"),
        copy.apply("最新"),
        copy.apply("周涨跌"),
        tabs,
        controls,
        scroll,
        rows,
        copy.apply("自选列表为空。"));
  }

  private static MarketRailContentV1.ActionV1 action(
      String id,
      String label,
      boolean enabled,
      boolean selected,
      boolean muted,
      Function<String, String> copy,
      Consumer<String> actionSink) {
    return new MarketRailContentV1.ActionV1(
        id,
        copy.apply(label),
        enabled,
        selected,
        muted
            ? MarketRailContentV1.ToneV1.MUTED
            : selected ? MarketRailContentV1.ToneV1.ACCENT : MarketRailContentV1.ToneV1.MUTED,
        () -> actionSink.accept(id));
  }
}
