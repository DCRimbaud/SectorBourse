/*
 * 职责：为生产证据场景与离线预览构造同一份公司研究 Content 样例。
 * 数据流：调用方传入页面分区、候选状态、视口高度与文本本地化函数；本类只输出不可变 Content。
 * 边界：不读取业务快照、存档或宿主对象，不绘制像素，也不把样例冒充真实 Presenter 数据。
 * 失败语义：文本本地化返回空值时回落到内置简体中文，避免预览或证据场景出现空标签。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;

/** 公司研究全部页签共用的可本地化夹具内容。 */
public final class CompanyResearchFixtureContentV1 {
  private static final String CANDIDATE_SHORT_STATUS = "候选";
  private static final String CANDIDATE_FACTION = "霸主";
  private static final String CANDIDATE_CATEGORY = "边疆";
  private static final String CANDIDATE_CATALOG_STATUS = "候选 / 产业未覆盖";
  private static final String DEFAULT_COMPANY = "科尔文材料集团";

  private final Function<String, String> localizer;
  private final Consumer<String> actionSink;

  private CompanyResearchFixtureContentV1(
      Function<String, String> localizer, Consumer<String> actionSink) {
    this.localizer = Objects.requireNonNull(localizer, "localizer");
    this.actionSink = Objects.requireNonNull(actionSink, "actionSink");
  }

  /**
   * 构造指定公司研究页签的共享夹具。
   *
   * <p>候选状态优先于分区选择：候选公司只有概览快照，不伪造经营、财务或股东数据。正常公司按 {@code section}
   * 返回对应页签内容；新闻页与生产一致，一次提供完整卡片列表并交给唯一纵向 ScrollView 展示，不再按旧分页容量切片。为保持预览证据场景调用签名稳定，{@code viewHeight}
   * 保留但不再参与新闻筛选。{@code localizer} 可为空，空时保留简体中文。
   */
  public static CompanyResearchContentV1 content(
      CompanyResearchSectionV1 section,
      boolean candidate,
      int viewHeight,
      Function<String, String> localizer,
      Consumer<String> actionSink) {
    CompanyResearchSectionV1 checkedSection = Objects.requireNonNull(section, "section");
    Function<String, String> checkedLocalizer = localizer == null ? value -> value : localizer;
    Consumer<String> checkedActions = Objects.requireNonNull(actionSink, "actionSink");
    return new CompanyResearchFixtureContentV1(checkedLocalizer, checkedActions)
        .content(candidate, Math.max(0, viewHeight), checkedSection);
  }

  /** 使用指定动作出口构造默认资讯页。 */
  public static CompanyResearchContentV1 content(Consumer<String> actionSink) {
    return content(CompanyResearchSectionV1.NEWS, false, 1080, null, actionSink);
  }

  /** 使用指定动作出口构造指定页签。 */
  public static CompanyResearchContentV1 content(
      CompanyResearchSectionV1 section, Consumer<String> actionSink) {
    // 1080 是生产证据场景的参考视口高度；新闻板使用同一纵向滚动容器承载全部卡片。
    return content(section, false, 1080, null, actionSink);
  }

  private CompanyResearchContentV1 content(
      boolean candidate, int viewHeight, CompanyResearchSectionV1 section) {
    List<String> labels = new ArrayList<String>();
    for (CompanyResearchSectionV1 item : CompanyResearchSectionV1.ordered()) {
      labels.add(sectionLabel(item));
    }
    int selected = section.index();
    if (candidate) {
      CompanyResearchContentV1.MetricsBlockV1 metrics =
          CompanyResearchContentV1.metrics(
              "",
              Arrays.asList(
                  new CompanyResearchContentV1.MetricV1(
                      t("上市状态"),
                      t(CANDIDATE_SHORT_STATUS),
                      "",
                      CompanyResearchContentV1.ToneV1.INFO),
                  new CompanyResearchContentV1.MetricV1(
                      t("势力"), t(CANDIDATE_FACTION), "AAB", CompanyResearchContentV1.ToneV1.TEXT),
                  new CompanyResearchContentV1.MetricV1(
                      t("行业"), t(CANDIDATE_CATEGORY), "", CompanyResearchContentV1.ToneV1.TEXT),
                  new CompanyResearchContentV1.MetricV1(
                      t("市场证据"),
                      t("N/A"),
                      t(CANDIDATE_CATALOG_STATUS),
                      CompanyResearchContentV1.ToneV1.MUTED)));
      CompanyResearchContentV1.SignalPanelV1 signal =
          new CompanyResearchContentV1.SignalPanelV1(
              t("当前经营与估值信号"),
              t("中性"),
              CompanyResearchContentV1.ToneV1.MUTED,
              0L,
              0L,
              t("N/A"),
              t("N/A"),
              Collections.singletonList(
                  new CompanyResearchContentV1.ProgressItemV1(
                      t("上市市场证据"), t("N/A"), 0f, CompanyResearchContentV1.ToneV1.MUTED)),
              Collections.<CompanyResearchContentV1.QuarterRowV1>emptyList(),
              "",
              t("该公司尚未上市。"));
      CompanyResearchContentV1.CoveragePanelV1 coverage =
          new CompanyResearchContentV1.CoveragePanelV1(
              t("研究覆盖"),
              t("N/A"),
              0f,
              Arrays.asList(
                  new CompanyResearchContentV1.StatV1(t("覆盖市场"), "0"),
                  new CompanyResearchContentV1.StatV1(t("观察窗口"), "0")),
              t("行业与主要供给商品"),
              t("N/A"),
              t("覆盖市场"),
              Collections.<String>emptyList(),
              t("覆盖来源"),
              Collections.<CompanyResearchContentV1.ProgressItemV1>emptyList());
      CompanyResearchContentV1.NewsFeedBlockV1 news =
          CompanyResearchContentV1.newsFeed(
              t("近期资讯"), "", null, Collections.<CompanyResearchContentV1.NewsCardV1>emptyList());
      return new CompanyResearchContentV1(
          labels,
          selected,
          Collections.<CompanyResearchContentV1.BlockV1>singletonList(
              CompanyResearchContentV1.overview(metrics, signal, coverage, news)),
          null);
    }
    switch (section) {
      case OPERATIONS_ASSETS:
        return new CompanyResearchContentV1(
            labels,
            selected,
            Collections.<CompanyResearchContentV1.BlockV1>singletonList(
                CompanyResearchContentV1.breakdown(
                    t("经营资产"),
                    t("产能、设施利用率与供给覆盖"),
                    Arrays.asList(
                        metric(t("产线数量"), "8", t("6 个来源"), CompanyResearchContentV1.ToneV1.TEXT),
                        metric(
                            t("设施利用率"), "78%", t("较上月 +3%"), CompanyResearchContentV1.ToneV1.FOCUS),
                        metric(t("覆盖市场"), "6", t("观察窗口 12"), CompanyResearchContentV1.ToneV1.TEXT)),
                    t("设施利用率"),
                    Arrays.asList(
                        progress(t("采矿设施"), "84%", 0.84f, CompanyResearchContentV1.ToneV1.INFO),
                        progress(t("精炼设施"), "72%", 0.72f, CompanyResearchContentV1.ToneV1.INFO),
                        progress(t("物流码头"), "61%", 0.61f, CompanyResearchContentV1.ToneV1.INFO),
                        progress(t("重型机械"), "68%", 0.68f, CompanyResearchContentV1.ToneV1.INFO)),
                    t("供给与覆盖"),
                    Arrays.asList(t("铁矿石"), t("精炼金属"), t("重型机械")),
                    t("覆盖市场 6 · 观察窗口 12"),
                    0.924f,
                    "92.4%",
                    t("设施分布"),
                    Arrays.asList(
                        detail(
                            t("阿克斯尼亚"), "84%", t("4 条产线"), CompanyResearchContentV1.ToneV1.FOCUS),
                        detail(t("深锚站"), "78%", t("3 条产线"), CompanyResearchContentV1.ToneV1.FOCUS),
                        detail(
                            t("奥斯提亚港"), "61%", t("2 条产线"), CompanyResearchContentV1.ToneV1.FOCUS),
                        detail(t("风蚀中枢"), "68%", t("2 条产线"), CompanyResearchContentV1.ToneV1.FOCUS),
                        detail(
                            t("其他市场"), "92.4%", t("6 个市场"), CompanyResearchContentV1.ToneV1.FOCUS)),
                    t("关键摘要"),
                    Arrays.asList(
                        keyValue(t("产线数量"), "8"),
                        keyValue(t("设施利用率"), "78%"),
                        keyValue(t("覆盖市场"), "6"),
                        keyValue(t("观察窗口"), "12")))),
            null);
      case FINANCIALS:
        return new CompanyResearchContentV1(
            labels,
            selected,
            Collections.<CompanyResearchContentV1.BlockV1>singletonList(
                CompanyResearchContentV1.breakdown(
                    t("财务"),
                    t("收入、成本与利润率趋势"),
                    Arrays.asList(
                        metric(
                            t("月营业收入"),
                            "513.00M",
                            t("同比 +4.8%"),
                            CompanyResearchContentV1.ToneV1.TEXT),
                        metric(
                            t("经营维护"),
                            "342.00M",
                            t("同比 +1.2%"),
                            CompanyResearchContentV1.ToneV1.TEXT),
                        metric(
                            t("经营利润"),
                            "171.00M",
                            t("利润率 33.3%"),
                            CompanyResearchContentV1.ToneV1.TEXT)),
                    t("季度趋势"),
                    Arrays.asList(
                        progress(t("收入"), "92%", 0.92f, CompanyResearchContentV1.ToneV1.FOCUS),
                        progress(t("经营维护"), "61%", 0.61f, CompanyResearchContentV1.ToneV1.INFO),
                        progress(t("经营利润"), "33%", 0.33f, CompanyResearchContentV1.ToneV1.INFO),
                        progress(t("利润率"), "74%", 0.74f, CompanyResearchContentV1.ToneV1.INFO)),
                    t("覆盖证据"),
                    Arrays.asList(t("本季 +4.8%"), t("近四季稳定"), t("覆盖 6/6")),
                    t("收入覆盖 6/6 · 维护覆盖 6/6"),
                    0.924f,
                    "92.4%",
                    t("季度进展"),
                    Arrays.asList(
                        detail("Q1", "148.00M", "+3.2%", CompanyResearchContentV1.ToneV1.POSITIVE),
                        detail("Q2", "154.00M", "+4.1%", CompanyResearchContentV1.ToneV1.POSITIVE),
                        detail("Q3", "159.00M", "+5.0%", CompanyResearchContentV1.ToneV1.POSITIVE),
                        detail("Q4", "171.00M", "+7.5%", CompanyResearchContentV1.ToneV1.POSITIVE),
                        detail(
                            t("滚动四季"),
                            "617.00M",
                            "+8.2%",
                            CompanyResearchContentV1.ToneV1.POSITIVE)),
                    t("关键摘要"),
                    Arrays.asList(
                        keyValue(t("月营业收入"), "513.00M"),
                        keyValue(t("经营维护"), "342.00M"),
                        keyValue(t("经营利润"), "171.00M"),
                        keyValue(t("利润率"), "33.3%")))),
            null);
      case OWNERSHIP:
        return new CompanyResearchContentV1(
            labels,
            selected,
            Collections.<CompanyResearchContentV1.BlockV1>singletonList(
                CompanyResearchContentV1.breakdown(
                    t("股东股本"),
                    t("股本结构、主要股东与我的持股"),
                    Arrays.asList(
                        metric(
                            t("总股本"), "10.00M", t("冻结于上市日"), CompanyResearchContentV1.ToneV1.TEXT),
                        metric(
                            t("我的持股"),
                            "120",
                            t("占比 0.0012%"),
                            CompanyResearchContentV1.ToneV1.TEXT),
                        metric(t("月股息"), "184.00", t("预估"), CompanyResearchContentV1.ToneV1.TEXT)),
                    t("股本结构"),
                    Arrays.asList(
                        progress(t("创始团队"), "52%", 0.52f, CompanyResearchContentV1.ToneV1.FOCUS),
                        progress(t("机构持股"), "28%", 0.28f, CompanyResearchContentV1.ToneV1.FOCUS),
                        progress(t("自由流通"), "20%", 0.20f, CompanyResearchContentV1.ToneV1.INFO),
                        progress(t("我的持股"), "2%", 0.02f, CompanyResearchContentV1.ToneV1.INFO)),
                    t("主要股东"),
                    Arrays.asList(t("创始 52%"), t("机构 28%"), t("流通 20%")),
                    t("我的持股 120 · 月股息预估 184.00"),
                    0.924f,
                    "92.4%",
                    t("持股明细"),
                    Arrays.asList(
                        detail(
                            t("创始团队"), "5.20M sh", "52.0%", CompanyResearchContentV1.ToneV1.FOCUS),
                        detail(
                            t("机构持股"), "2.80M sh", "28.0%", CompanyResearchContentV1.ToneV1.FOCUS),
                        detail(
                            t("自由流通"), "2.00M sh", "20.0%", CompanyResearchContentV1.ToneV1.INFO),
                        detail(
                            t("我的持股"), "120 sh", "0.0012%", CompanyResearchContentV1.ToneV1.INFO),
                        detail(
                            t("合计"), "10.00M sh", "100.0%", CompanyResearchContentV1.ToneV1.FOCUS)),
                    t("关键摘要"),
                    Arrays.asList(
                        keyValue(t("总股本"), "10.00M"),
                        keyValue(t("我的持股"), "120"),
                        keyValue(t("自由流通"), "20.0%"),
                        keyValue(t("月股息"), "184.00")))),
            null);
      case NEWS:
        return newsBoard(labels, selected, viewHeight);
      case OVERVIEW:
      default:
        return overview(labels, selected);
    }
  }

  private CompanyResearchContentV1 overview(List<String> labels, int selected) {
    float[] priceTrend = fixturePriceTrend();
    float[] marketCapTrend = new float[priceTrend.length];
    for (int index = 0; index < priceTrend.length; index++) {
      marketCapTrend[index] = priceTrend[index] / 100f;
    }
    CompanyResearchContentV1.MetricsBlockV1 metrics =
        CompanyResearchContentV1.metrics(
            "",
            Arrays.asList(
                new CompanyResearchContentV1.MetricV1(
                    t("最新价"),
                    "1,367.70",
                    t("↑ 0.09% 当日"),
                    CompanyResearchContentV1.ToneV1.POSITIVE,
                    priceTrend),
                new CompanyResearchContentV1.MetricV1(
                    t("市值"),
                    "13.68B",
                    t("总股本 1,000 万股"),
                    CompanyResearchContentV1.ToneV1.TEXT,
                    marketCapTrend),
                metric(
                    t("月营业收入"),
                    "513.00M",
                    t("月经营结果（估算） +171.00M"),
                    CompanyResearchContentV1.ToneV1.POSITIVE),
                metric(
                    t("基本面参考"),
                    "1,688.00",
                    t("↑ 23.4% 空间"),
                    CompanyResearchContentV1.ToneV1.FOCUS)));
    CompanyResearchContentV1.SignalPanelV1 signal =
        new CompanyResearchContentV1.SignalPanelV1(
            t("当前经营与估值信号"),
            t("偏多"),
            CompanyResearchContentV1.ToneV1.POSITIVE,
            533_500L,
            43_200L,
            t("多 92.5%"),
            t("空 7.5%"),
            Arrays.asList(
                progress(t("经营快报"), "+171.00M", 0.82f, CompanyResearchContentV1.ToneV1.POSITIVE),
                progress(t("估值空间"), "+10.2%", 0.62f, CompanyResearchContentV1.ToneV1.FOCUS),
                progress(t("经营利润率"), "33.3%", 0.66f, CompanyResearchContentV1.ToneV1.INFO)),
            Arrays.asList(
                new CompanyResearchContentV1.QuarterRowV1(
                    "205 Q2", "128.00M", "--", CompanyResearchContentV1.ToneV1.MUTED),
                new CompanyResearchContentV1.QuarterRowV1(
                    "205 Q3", "145.00M", "+13.3%", CompanyResearchContentV1.ToneV1.POSITIVE),
                new CompanyResearchContentV1.QuarterRowV1(
                    "205 Q4", "155.00M", "+6.9%", CompanyResearchContentV1.ToneV1.POSITIVE),
                new CompanyResearchContentV1.QuarterRowV1(
                    "206 Q1", "171.00M", "+10.3%", CompanyResearchContentV1.ToneV1.POSITIVE)),
            t("季度快照"),
            t("经营利润率 33.3% · 6/6 来源"));
    CompanyResearchContentV1.CoveragePanelV1 coverage =
        new CompanyResearchContentV1.CoveragePanelV1(
            t("经营覆盖"),
            "92.4%",
            0.924f,
            Arrays.asList(
                new CompanyResearchContentV1.StatV1(t("覆盖市场"), "6"),
                new CompanyResearchContentV1.StatV1(t("观察窗口"), "12")),
            t("主要供给"),
            t("铁矿石、精炼金属、重型机械"),
            t("覆盖市场"),
            Arrays.asList(t("阿克斯尼亚"), t("深锚站"), t("奥斯提亚港")),
            t("覆盖来源"),
            Arrays.asList(
                progress(t("经营记录"), "96%", 0.96f, CompanyResearchContentV1.ToneV1.FOCUS),
                progress(t("市场需求"), "91%", 0.91f, CompanyResearchContentV1.ToneV1.FOCUS),
                progress(t("成本资料"), "89%", 0.89f, CompanyResearchContentV1.ToneV1.FOCUS)));
    CompanyResearchContentV1.NewsFeedBlockV1 news =
        CompanyResearchContentV1.newsFeed(
            t("近期资讯"),
            t("查看全部 →"),
            () -> actionSink.accept("company.research.tab"),
            newsCards(false).subList(0, 3));
    return new CompanyResearchContentV1(
        labels,
        selected,
        Collections.<CompanyResearchContentV1.BlockV1>singletonList(
            CompanyResearchContentV1.overview(metrics, signal, coverage, news)),
        null);
  }

  private CompanyResearchContentV1 newsBoard(List<String> labels, int selected, int viewHeight) {
    List<CompanyResearchContentV1.NewsFilterV1> filters =
        Arrays.asList(
            newsFilter("all", t("全部"), 0),
            newsFilter("operations", t("经营"), 0),
            newsFilter("risk", t("风险"), 0),
            newsFilter("market", t("行情"), 0),
            newsFilter("corporate", t("公司行动"), 0),
            newsFilter("report", t("报告"), 0));
    List<CompanyResearchContentV1.NewsCardV1> all = newsCards(true);
    CompanyResearchContentV1.NewsBoardBlockV1 board =
        CompanyResearchContentV1.newsBoard(t("公司资讯"), filters, t("全部历史"), all, t("当前分类没有可显示的资讯。"));
    return new CompanyResearchContentV1(
        labels, selected, Collections.<CompanyResearchContentV1.BlockV1>singletonList(board), null);
  }

  private CompanyResearchContentV1.NewsFilterV1 newsFilter(
      String id, String label, int selectedIndex) {
    int index =
        id.equals("all")
            ? 0
            : id.equals("operations")
                ? 1
                : id.equals("risk") ? 2 : id.equals("market") ? 3 : id.equals("corporate") ? 4 : 5;
    return new CompanyResearchContentV1.NewsFilterV1(
        id,
        label,
        selectedIndex == index,
        true,
        () -> actionSink.accept("sxb.company.news.filter:" + id));
  }

  private List<CompanyResearchContentV1.NewsCardV1> newsCards(boolean full) {
    List<CompanyResearchContentV1.NewsCardV1> cards =
        new ArrayList<CompanyResearchContentV1.NewsCardV1>();
    cards.add(
        newsCard(
            "q1",
            "03-26",
            t("经营报告"),
            CompanyResearchContentV1.NewsCategoryV1.REPORT,
            t("科尔文材料集团2026年第一季度经营快报：盈利"),
            t("公司目前覆盖 6 个市场，整体数据覆盖率 92.4%；经营收入与产能利用率同步改善。"),
            t("经营收入保持增长，资产基础与总股本数据已更新。"),
            t("2026 年第一季度"),
            t("盈利"),
            CompanyResearchContentV1.ToneV1.POSITIVE,
            PlayerFactionColorPresetV1.PURPLE.displayArgb()));
    cards.add(
        newsCard(
            "risk-1",
            "03-24",
            t("风险"),
            CompanyResearchContentV1.NewsCategoryV1.RISK,
            t("红条誓言者集结舰队，目标指向阿克斯尼亚"),
            t("远征进入准备阶段，目标市场及其产业链公司风险敞口上升。"),
            t("远征车队正在准备封锁并尝试占领目标星球，目标市场与当地产业链公司面临风险敞口；行动仍可能被防御力量或谈判中止。"),
            t("阿克斯尼亚"),
            t("偏空 -0.0108%"),
            CompanyResearchContentV1.ToneV1.NEGATIVE,
            PlayerFactionColorPresetV1.AMBER.displayArgb()));
    cards.add(
        newsCard(
            "corp-1",
            "03-22",
            t("公司行动"),
            CompanyResearchContentV1.NewsCategoryV1.CORPORATE,
            t("科尔文材料集团完成第二轮上市观察"),
            t("公司完成两轮完整观察并进入挂牌交易状态，后续交易与披露按上市规则执行。"),
            t("公司完成两轮完整观察并进入挂牌交易状态。上市状态变化会先反映到公司新闻与覆盖权重，实际经营影响仍需后续财务数据确认。"),
            t("公司"),
            t("中性"),
            CompanyResearchContentV1.ToneV1.INFO,
            PlayerFactionColorPresetV1.BLUE.displayArgb()));
    if (full) {
      cards.add(
          newsCard(
              "ops-1",
              "03-20",
              t("经营"),
              CompanyResearchContentV1.NewsCategoryV1.OPERATIONS,
              t("阿克斯尼亚重型机械产线完成升级"),
              t("产线升级提高了单位产出效率，市场将关注后续产能利用率与订单兑现。"),
              t("产线升级提高了单位产出效率，市场将关注后续产能利用率与订单兑现。对相关材料公司而言，设备投资能否转化为持续现金流比单日涨幅更重要。"),
              t("阿克斯尼亚"),
              t("偏多 +0.0160%"),
              CompanyResearchContentV1.ToneV1.POSITIVE,
              PlayerFactionColorPresetV1.CYAN.displayArgb()));
      cards.add(
          newsCard(
              "risk-2",
              "03-18",
              t("风险"),
              CompanyResearchContentV1.NewsCategoryV1.RISK,
              t("风蚀中枢护航费率上升，物流成本承压"),
              t("区域冲突提高了运输与保险成本，相关商品交付周期可能拉长。"),
              t("区域冲突提高了运输与保险成本，相关商品交付周期可能拉长。价格和成交会先于财报反映压力，后续仍需核对库存、航线与公司披露。"),
              t("风蚀中枢"),
              t("偏空 -0.0252%"),
              CompanyResearchContentV1.ToneV1.NEGATIVE,
              PlayerFactionColorPresetV1.AMBER.displayArgb()));
      cards.add(
          newsCard(
              "ops-2",
              "03-15",
              t("行情"),
              CompanyResearchContentV1.NewsCategoryV1.MARKET,
              t("深锚站至阿克斯尼亚航线恢复"),
              t("航线恢复缩短运输周期并带动补库需求，沿线市场的供给预期随之改善。"),
              t("航线恢复缩短运输周期并带动补库需求，沿线市场的供给预期随之改善。市场将观察实际成交能否维持，以及库存回补是否转化为持续订单。"),
              t("深锚站"),
              t("偏多 +0.0122%"),
              CompanyResearchContentV1.ToneV1.POSITIVE,
              PlayerFactionColorPresetV1.CYAN.displayArgb()));
      cards.add(
          newsCard(
              "corp-2",
              "03-12",
              t("公司行动"),
              CompanyResearchContentV1.NewsCategoryV1.CORPORATE,
              t("科尔文材料集团确定本期股权登记日"),
              t("本期股息登记日已经确定，持有 120 股的投资者预计对应 184.00 信用点。"),
              t("本期股息登记日已经确定，持有 120 股的投资者预计对应 184.00 信用点。登记与派息安排会进入公司行动档案，实际金额以结算记录为准。"),
              t("公司"),
              t("中性"),
              CompanyResearchContentV1.ToneV1.INFO,
              PlayerFactionColorPresetV1.BLUE.displayArgb()));
      cards.add(
          newsCard(
              "risk-3",
              "03-10",
              t("风险"),
              CompanyResearchContentV1.NewsCategoryV1.RISK,
              t("主力精炼设施维护成本上升"),
              t("阿克斯尼亚精炼设施维护支出增加，市场下调了季度利润率预期。"),
              t("阿克斯尼亚精炼设施维护支出增加，市场下调了季度利润率预期。后续需要关注停工时长、替代供给和公司是否调整产量或售价。"),
              t("阿克斯尼亚"),
              t("偏空 -0.0084%"),
              CompanyResearchContentV1.ToneV1.NEGATIVE,
              PlayerFactionColorPresetV1.AMBER.displayArgb()));
    }
    return cards;
  }

  private CompanyResearchContentV1.NewsCardV1 newsCard(
      String id,
      String date,
      String category,
      CompanyResearchContentV1.NewsCategoryV1 kind,
      String title,
      String summary,
      String body,
      String market,
      String bias,
      CompanyResearchContentV1.ToneV1 tone,
      int companyColor) {
    return new CompanyResearchContentV1.NewsCardV1(
        id,
        date,
        category,
        kind,
        title,
        summary,
        // 生产正文以导语段开头，详情弹窗会去掉重复前缀；夹具保持相同的“导语 + 展开 + 背景解读”顺序。
        summary
            + "\n\n"
            + body
            + "\n\n"
            + t("后续仍需结合市场成交、产能变化、库存与公司披露继续核验。本页展示的是当前已提交快照，不会替代后续财报与结算记录。")
            + "\n\n"
            + t("阅读这类资讯时，应区分已经兑现的经营结果、正在发生的市场事件和仍停留在计划阶段的安排，避免把单一事件直接等同于长期现金流。"),
        market,
        bias,
        tone,
        Arrays.asList(
            new CompanyResearchContentV1.NewsHighlightV1(DEFAULT_COMPANY, companyColor),
            new CompanyResearchContentV1.NewsHighlightV1(
                t("风险"), CompanyResearchContentV1.ToneV1.WARNING),
            new CompanyResearchContentV1.NewsHighlightV1(bias, tone)),
        () -> actionSink.accept("sxb.company.news.open:" + id));
  }

  private static CompanyResearchContentV1.MetricV1 metric(
      String label, String value, String caption, CompanyResearchContentV1.ToneV1 tone) {
    return new CompanyResearchContentV1.MetricV1(label, value, caption, tone);
  }

  private static CompanyResearchContentV1.ProgressItemV1 progress(
      String label, String value, float progress, CompanyResearchContentV1.ToneV1 tone) {
    return new CompanyResearchContentV1.ProgressItemV1(label, value, progress, tone);
  }

  private static CompanyResearchContentV1.DetailRowV1 detail(
      String label, String value, String trailing, CompanyResearchContentV1.ToneV1 tone) {
    return new CompanyResearchContentV1.DetailRowV1(label, value, trailing, tone);
  }

  private static CompanyResearchContentV1.KeyValueV1 keyValue(String label, String value) {
    return new CompanyResearchContentV1.KeyValueV1(label, value);
  }

  /**
   * 构造 720 个交易日的确定性价格样本，长度与生产公司页两年迷你趋势一致。
   *
   * <p>趋势只用于验证共享无边框折线组件、24 控制点、方向色和箭头；真实页面从 committed 价格历史 读取最多两年日收盘，预览不另画一套形状。
   */
  private static float[] fixturePriceTrend() {
    int count = MetricStripViewV1.MAX_RENDERABLE_SPARKLINE_POINTS;
    float[] values = new float[count];
    for (int index = 0; index < count; index++) {
      double progress = index / (double) (count - 1);
      values[index] =
          (float)
              (1348d
                  + 19.7d * progress
                  + 7.8d * Math.sin(Math.PI * 2.6d * progress)
                  + 2.4d * Math.sin(Math.PI * 5.4d * progress));
    }
    return values;
  }

  private String sectionLabel(CompanyResearchSectionV1 section) {
    switch (section) {
      case OVERVIEW:
        return t("概览");
      case OPERATIONS_ASSETS:
        return t("经营资产");
      case FINANCIALS:
        return t("财务");
      case OWNERSHIP:
        return t("股东股本");
      case NEWS:
        return t("资讯");
      default:
        throw new IllegalArgumentException("unsupported company section: " + section);
    }
  }

  private String t(String value) {
    String localized = localizer.apply(value);
    return localized == null || localized.isEmpty() ? value : localized;
  }
}
