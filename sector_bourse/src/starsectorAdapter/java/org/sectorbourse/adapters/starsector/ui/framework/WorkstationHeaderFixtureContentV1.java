/*
 * 职责：为生产证据场景和离线预览提供 TradingWorkstationHeaderViewV1.Content 的唯一确定性夹具。
 * 数据流：当前工作区、翻译函数与动作出口共同生成导航、占位入口、行业广度、时钟和资金四栏。
 * 不变量：一级导航顺序与 WorkspaceId.id() 和真实输入路由一致，交易总监/指数保持禁用且不伪造动作。
 * 边界：只生成共享样例内容，不读取会话、市场快照或存档；真实 Presenter 仍从会话动态格式化数据。
 * 失败语义：空工作区、翻译函数或动作出口在构造期拒绝；禁用入口的回调只允许空操作，不进入路由。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.sectorbourse.ui.WorkspaceId;

/** 顶部命令栏唯一共享夹具；预览和证据场景只替换翻译函数与动作出口。 */
public final class WorkstationHeaderFixtureContentV1 {
  private static final WorkspaceId[] PRIMARY_WORKSPACES = {
    WorkspaceId.INSTRUMENT,
    WorkspaceId.MARKETS,
    WorkspaceId.ORDERS,
    WorkspaceId.ACCOUNT,
    WorkspaceId.COMPANY_RESEARCH
  };
  private static final String[] PRIMARY_LABELS = {"交易", "行情", "订单", "账户", "公司"};
  private static final String[] SECTOR_LABELS = {
    "农业", "水产", "采矿", "精炼", "能源加工", "重工业", "消费品", "服务"
  };
  private static final String[] SECTOR_CHANGES = {
    "+0.06%", "-0.12%", "+0.70%", "+0.20%", "+0.31%", "-0.44%", "+0.18%", "-0.03%"
  };
  private static final SectorBreadthTableViewV1.ToneV1[] SECTOR_TONES = {
    SectorBreadthTableViewV1.ToneV1.POSITIVE,
    SectorBreadthTableViewV1.ToneV1.NEGATIVE,
    SectorBreadthTableViewV1.ToneV1.POSITIVE,
    SectorBreadthTableViewV1.ToneV1.POSITIVE,
    SectorBreadthTableViewV1.ToneV1.POSITIVE,
    SectorBreadthTableViewV1.ToneV1.NEGATIVE,
    SectorBreadthTableViewV1.ToneV1.POSITIVE,
    SectorBreadthTableViewV1.ToneV1.NEGATIVE
  };

  private WorkstationHeaderFixtureContentV1() {}

  /**
   * 构造与生产命令栏同拓扑的样本内容。
   *
   * <p>一级导航按钮使用 {@link WorkspaceId#id()} 作为控件 ID 与动作后缀，保证 {@code sxb.workspace:company_research}
   * 这类真实路由不会被夹具改写成另外一套拼写。 舷窗使用独立右侧入口； 交易总监和指数是已登记的禁用占位，虽然 View 仍为它们创建按钮，但回调不能产生动作。 资金栏固定
   * 为四项、行业广度固定为八项，避免预览或证据场景各自改变结构后才暴露布局漂移。
   */
  public static TradingWorkstationHeaderViewV1.Content create(
      WorkspaceId selectedWorkspace, Function<String, String> copy, Consumer<String> actionSink) {
    WorkspaceId selected = Objects.requireNonNull(selectedWorkspace, "selectedWorkspace");
    Function<String, String> text = Objects.requireNonNull(copy, "copy");
    Consumer<String> actions = Objects.requireNonNull(actionSink, "actionSink");

    List<TradingNavigationViewV1.Item> primary =
        new ArrayList<TradingNavigationViewV1.Item>(PRIMARY_WORKSPACES.length);
    for (int index = 0; index < PRIMARY_WORKSPACES.length; index++) {
      WorkspaceId workspace = PRIMARY_WORKSPACES[index];
      primary.add(
          new TradingNavigationViewV1.Item(
              workspace.id(),
              text.apply(PRIMARY_LABELS[index]),
              true,
              workspace == selected,
              () -> actions.accept("sxb.workspace:" + workspace.id())));
    }

    TradingNavigationViewV1.Item porthole =
        new TradingNavigationViewV1.Item(
            WorkspaceId.PORTHOLE.id(),
            text.apply("舷窗"),
            true,
            selected == WorkspaceId.PORTHOLE,
            () -> actions.accept("sxb.workspace:" + WorkspaceId.PORTHOLE.id()));
    // 两个未实现入口仍由 View 构造出禁用按钮并进入数据链清单；空回调明确表达不会发出路由。
    TradingNavigationViewV1.Item tradeDirector =
        new TradingNavigationViewV1.Item(
            "trade-director", text.apply("交易总监"), false, false, () -> {});
    TradingNavigationViewV1.Item index =
        new TradingNavigationViewV1.Item("index", text.apply("指数"), false, false, () -> {});

    List<SectorBreadthTableViewV1.EntryV1> sectorEntries =
        new ArrayList<SectorBreadthTableViewV1.EntryV1>(SECTOR_LABELS.length);
    for (int sectorIndex = 0; sectorIndex < SECTOR_LABELS.length; sectorIndex++) {
      sectorEntries.add(
          new SectorBreadthTableViewV1.EntryV1(
              text.apply(SECTOR_LABELS[sectorIndex]),
              SECTOR_CHANGES[sectorIndex],
              SECTOR_TONES[sectorIndex]));
    }

    TradingWorkstationHeaderViewV1.Navigation navigation =
        new TradingWorkstationHeaderViewV1.Navigation(
            primary, porthole, tradeDirector, index, sectorEntries);
    return new TradingWorkstationHeaderViewV1.Content(
        text.apply("3月 26日, 206"),
        "12:21",
        Arrays.asList(
            new TradingWorkstationHeaderViewV1.FundsMetricV1(text.apply("净资产"), "1.24M cr"),
            new TradingWorkstationHeaderViewV1.FundsMetricV1(text.apply("现金余额"), "824.20K cr"),
            new TradingWorkstationHeaderViewV1.FundsMetricV1(text.apply("总负债"), "428.60K cr"),
            new TradingWorkstationHeaderViewV1.FundsMetricV1(text.apply("可用保证金"), "612.40K cr")),
        text.apply("关闭") + " [ESC]",
        () -> actions.accept("sxb.close"),
        navigation);
  }
}
