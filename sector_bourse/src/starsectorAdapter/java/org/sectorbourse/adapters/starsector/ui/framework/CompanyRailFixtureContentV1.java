/*
 * 职责：为公司左轨、候选公司列表与势力/行业筛选浮窗提供生产证据场景和离线预览共用的唯一 Content 工厂。
 * 数据流：翻译函数只转换展示文字，动作出口只接收真实 sxb.company.* 与公司选择动作键，View 由框架持有。
 * 不变量：搜索、筛选、清除、滚动与行选择使用生产视图 ID；行容量按真实视口高度调用 CompanyRailViewV1 规则。
 * 边界：只生成确定性公司样本，不读取目录、市场或存档；真实 Presenter 仍从 committed 快照动态注入公司集合。
 * 失败语义：空翻译或动作出口立即拒绝；行数与浮窗宽度夹紧到安全范围，避免负容量和越界命中。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;

/** 公司左轨与筛选浮窗共享夹具。 */
public final class CompanyRailFixtureContentV1 {
  private static final String DEFAULT_COMPANY = "科尔文材料集团";
  private static final String CANDIDATE_COMPANY = "霸主前沿产业集团";
  private static final String CANDIDATE_CATEGORY = "边疆";
  private static final int MAX_ROWS = 64;
  private static final int MAX_POPOVER_WIDTH = 260;
  private static final int MAX_POPOVER_HEIGHT = 280;

  private static final String[] PUBLIC_NAMES = {
    "科尔文材料集团",
    "晶格材料集团",
    "奥雷利安工业集团",
    "哈尔登民生集团",
    "三相基因集团",
    "速子矢量集团",
    "远洋系统集团",
    "深锚资源系统",
    "天工集团",
    "圣化金属合作社"
  };
  private static final String[] PUBLIC_TICKERS = {
    "CMG", "LMC", "AIG", "HCL", "TGG", "TVG", "OSG", "DRS", "TGG", "SMC"
  };
  private static final String[] PUBLIC_SECTORS = {
    "采矿", "资源", "工业", "民生", "生医", "防务", "物流", "采矿", "制造", "精炼"
  };
  private static final String[] PUBLIC_STATUSES = {
    "上市", "上市", "上市", "上市", "上市", "上市", "上市", "停牌", "上市", "上市"
  };
  private static final String[] CANDIDATE_NAMES = {
    "霸主前沿产业集团",
    "霸主卡西安军医",
    "蓝流渔业合作社",
    "真知消费集团",
    "速子科技前沿产业集团",
    "速子三相生医",
    "英仙萨耳珀东生医",
    "英仙子午线新业",
    "辛达普拉克斯新业",
    "卢德慈誓医疗",
    "自由医师合作社",
    "天工螺旋生医"
  };
  private static final String[] CANDIDATE_STATUSES = {
    "候选", "候选", "待上市", "待上市", "候选", "候选",
    "候选", "候选", "候选", "候选", "候选", "候选"
  };

  private CompanyRailFixtureContentV1() {}

  /**
   * 构造公司左轨内容。
   *
   * <p>行容量由共享 View 根据真实视口高度计算，超过容量的样本同时生成 RailScrollV1，确保生产与预览 使用同一滚动窗口边界。行动作使用 instrument/catalog
   * 选择键，筛选和清除动作直接路由生产选项。
   */
  public static CompanyRailContentV1 create(
      boolean candidateMode,
      int rowCount,
      int viewHeight,
      boolean factionActive,
      boolean industryActive,
      Function<String, String> copy,
      Consumer<String> actionSink) {
    Function<String, String> text = Objects.requireNonNull(copy, "copy");
    Consumer<String> actions = Objects.requireNonNull(actionSink, "actionSink");
    int boundedRows = Math.max(1, Math.min(MAX_ROWS, rowCount));
    CompanyRailContentV1.SearchV1 search =
        new CompanyRailContentV1.SearchV1(
            "company-rail-search",
            "",
            text.apply("搜索公司、行业或势力"),
            text.apply("查找"),
            true,
            () -> actions.accept("sxb.company.search.apply"),
            value -> actions.accept("sxb.company.search.change"),
            value -> actions.accept("sxb.company.search.apply"),
            () -> actions.accept("sxb.company.search.cancel"));
    List<CompanyRailContentV1.ActionV1> filters =
        Arrays.asList(
            cycleFilter("sxb.company.faction.cycle", "势力", factionActive, actions, text),
            cycleFilter("sxb.company.industry.cycle", "行业", industryActive, actions, text),
            cycleFilter("sxb.company.status.cycle", "状态", false, actions, text));
    List<CompanyRailContentV1.SelectionV1> selections =
        new ArrayList<CompanyRailContentV1.SelectionV1>(2);
    if (factionActive) {
      selections.add(
          new CompanyRailContentV1.SelectionV1(
              "faction", text.apply("势力"), text.apply("霸主"), CompanyRailContentV1.ToneV1.ACCENT));
    }
    if (industryActive) {
      selections.add(
          new CompanyRailContentV1.SelectionV1(
              "industry", text.apply("行业"), text.apply("采矿"), CompanyRailContentV1.ToneV1.ACCENT));
    }
    CompanyRailContentV1.ActionV1 clearAction =
        factionActive || industryActive
            ? new CompanyRailContentV1.ActionV1(
                "company-clear-filters",
                text.apply("清除"),
                true,
                false,
                CompanyRailContentV1.ToneV1.INFO,
                () -> actions.accept("sxb.company.filters.clear"))
            : null;
    String selectedName = candidateMode ? CANDIDATE_COMPANY : DEFAULT_COMPANY;
    List<CompanyRailContentV1.RowV1> rows = new ArrayList<CompanyRailContentV1.RowV1>(boundedRows);
    for (int index = 0; index < boundedRows; index++) {
      String sourceName =
          candidateMode
              ? CANDIDATE_NAMES[index % CANDIDATE_NAMES.length]
              : PUBLIC_NAMES[index % PUBLIC_NAMES.length];
      String sourceStatus =
          candidateMode
              ? CANDIDATE_STATUSES[index % CANDIDATE_STATUSES.length]
              : PUBLIC_STATUSES[index % PUBLIC_STATUSES.length];
      String name = text.apply(sourceName);
      String status = text.apply(sourceStatus);
      String subtitle;
      String rowKey;
      String selectionAction;
      if (candidateMode) {
        subtitle = "AAB · " + text.apply(CANDIDATE_CATEGORY);
        String companyId = "candidate-" + index;
        rowKey = "catalog:" + companyId;
        selectionAction = "sxb.select-company-catalog:" + companyId;
      } else {
        String ticker = PUBLIC_TICKERS[index % PUBLIC_TICKERS.length];
        String sector = PUBLIC_SECTORS[index % PUBLIC_SECTORS.length];
        subtitle = ticker + " · " + text.apply(sector);
        // 样本中同一 ticker 可能跨行业复用；序号后缀保证 selectionKey 唯一，避免 View 拒绝重复行。
        String instrumentId = ticker + "-" + index;
        rowKey = "instrument:" + instrumentId;
        selectionAction = "sxb.select-market:" + instrumentId;
      }
      int colorPreset = index % PlayerFactionColorPresetV1.values().length;
      rows.add(
          new CompanyRailContentV1.RowV1(
              rowKey,
              name,
              subtitle,
              status,
              tone(sourceStatus),
              sourceName.equals(selectedName) && index < (candidateMode ? 12 : 10),
              PlayerFactionColorPresetV1.values()[colorPreset].displayArgb(),
              () -> actions.accept(selectionAction)));
    }
    int visibleRows =
        CompanyRailViewV1.rowCapacity(
            viewHeight, factionActive || industryActive, selections.size(), false);
    RailScrollV1 scroll =
        boundedRows > visibleRows
            ? new RailScrollV1(
                0, visibleRows, boundedRows, ignored -> actions.accept("sxb.company.scroll"))
            : null;
    return TradingWorkstationProductionSceneV1.buildCompanyRail(
        text.apply("公司列表"),
        Integer.toString(boundedRows),
        "",
        "",
        search,
        filters,
        selections,
        clearAction,
        scroll,
        rows,
        text.apply("当前没有可查看的上市公司。"));
  }

  /** 返回筛选浮窗的固定高度预算；选项行高度和间距与 CompanyFilterPopoverV1 保持一致。 */
  public static int popoverHeight(boolean factionFilter) {
    int optionCount = factionFilter ? 4 : 5;
    return Math.max(86, Math.min(MAX_POPOVER_HEIGHT, 16 + 22 + 6 + optionCount * 32));
  }

  /**
   * 构造势力或行业筛选浮窗。
   *
   * <p>选项 ID 与 sxb.company.*.select: 前缀完全一致，选中的默认值由调用方显式传入；生产证据场景和预览
   * 只负责决定浮窗尺寸、锚点和当前选择，不复制选项列表或绑定规则。
   */
  public static CompanyFilterPopoverV1 popover(
      boolean factionFilter,
      String selectedId,
      int availableWidth,
      Function<String, String> copy,
      Consumer<String> actionSink) {
    Function<String, String> text = Objects.requireNonNull(copy, "copy");
    Consumer<String> actions = Objects.requireNonNull(actionSink, "actionSink");
    int width = Math.max(1, Math.min(MAX_POPOVER_WIDTH, availableWidth));
    String[] ids =
        factionFilter
            ? new String[] {"", "hegemony", "persean", "independent"}
            : new String[] {"", "mining", "refining", "heavy_industry", "agriculture"};
    String[] labels =
        factionFilter
            ? new String[] {"全部势力", "霸主", "英仙座联盟", "独立"}
            : new String[] {"全部行业", "采矿", "精炼", "重工业", "农业"};
    String prefix = factionFilter ? "sxb.company.faction.select:" : "sxb.company.industry.select:";
    List<CompanyFilterPopoverV1.OptionV1> options =
        new ArrayList<CompanyFilterPopoverV1.OptionV1>(ids.length);
    for (int index = 0; index < ids.length; index++) {
      String id = ids[index];
      options.add(
          new CompanyFilterPopoverV1.OptionV1(
              id,
              text.apply(labels[index]),
              id.equals(selectedId),
              () -> actions.accept(prefix + id)));
    }
    return new CompanyFilterPopoverV1(
        width,
        popoverHeight(factionFilter),
        text.apply(factionFilter ? "势力" : "行业"),
        UiProductionDataChainV1.COMPANY_FILTER_OPTION_BINDING,
        options);
  }

  private static CompanyRailContentV1.ActionV1 cycleFilter(
      String id,
      String label,
      boolean selected,
      Consumer<String> actionSink,
      Function<String, String> copy) {
    return new CompanyRailContentV1.ActionV1(
        id,
        copy.apply(label),
        true,
        selected,
        selected ? CompanyRailContentV1.ToneV1.ACCENT : CompanyRailContentV1.ToneV1.MUTED,
        () -> actionSink.accept(id));
  }

  private static CompanyRailContentV1.ToneV1 tone(String status) {
    if ("上市".equals(status) || "可交易".equals(status)) {
      return CompanyRailContentV1.ToneV1.SUCCESS;
    }
    if ("停牌".equals(status) || "已暂停".equals(status)) {
      return CompanyRailContentV1.ToneV1.WARNING;
    }
    if ("退市".equals(status)) {
      return CompanyRailContentV1.ToneV1.CRITICAL;
    }
    if ("待上市".equals(status)) {
      return CompanyRailContentV1.ToneV1.INFO;
    }
    if ("已批准".equals(status) || "审核中".equals(status) || "待挂牌".equals(status)) {
      return CompanyRailContentV1.ToneV1.ACCENT;
    }
    return CompanyRailContentV1.ToneV1.MUTED;
  }
}
