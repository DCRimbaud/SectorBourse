/*
 * 职责：为公司研究右侧检查器提供生产证据场景与离线预览共用的唯一 CompanyInspectorContentV1 夹具。
 * 数据流：候选/已上市分支、新闻页签状态、文案翻译函数与动作出口输出完整报价、持仓和公司状态。
 * 不变量：候选禁用契约、覆盖数据、按钮文案、动作 ID 与 translation 在构造阶段一次确定；不复制 View。
 * 边界：只提供确定性样例，不读取真实公司或账户；运行时 Presenter 仍从真实快照构造生产内容。
 * 失败语义：空翻译函数或动作出口立即拒绝；非法新闻状态由调用方布尔契约表达。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Arrays;
import java.util.Collections;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/** 公司研究右侧检查器唯一共享夹具。 */
public final class CompanyInspectorFixtureContentV1 {
  private static final String CANDIDATE_COMPANY = "霸主前沿产业集团";

  private CompanyInspectorFixtureContentV1() {}

  /**
   * 构造公司检查器内容。
   *
   * @param candidate 是否展示未上市候选公司的禁用布局
   * @param newsSectionActive 当前是否位于新闻页签，决定底部公告动作是否退出
   * @param copy 展示文案翻译函数；生产证据传恒等函数，预览传英语词表
   * @param actionSink 稳定动作出口；预览可传空操作，生产证据记录动作 ID
   */
  public static CompanyInspectorContentV1 create(
      boolean candidate,
      boolean newsSectionActive,
      Function<String, String> copy,
      Consumer<String> actionSink) {
    Objects.requireNonNull(copy, "copy");
    Objects.requireNonNull(actionSink, "actionSink");
    if (candidate) {
      String notAvailable = copy.apply("N/A");
      return new CompanyInspectorContentV1(
          new CompanyInspectorContentV1.QuoteV1(
              copy.apply("交易快照"),
              copy.apply("候选"),
              CompanyResearchContentV1.ToneV1.INFO,
              notAvailable,
              "",
              CompanyResearchContentV1.ToneV1.MUTED,
              Arrays.asList(
                  new CompanyInspectorContentV1.KeyValueV1(copy.apply("势力"), copy.apply("霸主")),
                  new CompanyInspectorContentV1.KeyValueV1(copy.apply("行业"), copy.apply("边疆")),
                  new CompanyInspectorContentV1.KeyValueV1(copy.apply("代码"), "AAB"),
                  new CompanyInspectorContentV1.KeyValueV1(copy.apply("目录状态"), copy.apply("候选"))),
              copy.apply("进入交易"),
              false,
              null),
          new CompanyInspectorContentV1.HoldingV1(
              copy.apply("我的持仓"),
              copy.apply("未持有"),
              0f,
              Collections.<CompanyInspectorContentV1.KeyValueV1>emptyList(),
              copy.apply("该公司尚未上市。")),
          new CompanyInspectorContentV1.StatusV1(
              copy.apply("公司状态"),
              copy.apply("候选"),
              CompanyResearchContentV1.ToneV1.INFO,
              Arrays.asList(
                  new CompanyInspectorContentV1.KeyValueV1(copy.apply("势力"), copy.apply("霸主")),
                  new CompanyInspectorContentV1.KeyValueV1(copy.apply("行业"), copy.apply("边疆")),
                  new CompanyInspectorContentV1.KeyValueV1(
                      copy.apply("目录公司"), copy.apply(CANDIDATE_COMPANY)),
                  new CompanyInspectorContentV1.KeyValueV1(copy.apply("代码"), "AAB"),
                  new CompanyInspectorContentV1.KeyValueV1(copy.apply("目录状态"), copy.apply("候选"))),
              copy.apply("数据覆盖"),
              notAvailable,
              0f,
              Collections.<CompanyInspectorContentV1.CoverageRowV1>emptyList(),
              copy.apply("查看全部公告"),
              false,
              null));
    }
    return new CompanyInspectorContentV1(
        new CompanyInspectorContentV1.QuoteV1(
            copy.apply("交易快照"),
            copy.apply("可交易"),
            CompanyResearchContentV1.ToneV1.SUCCESS,
            "1367.70",
            "+0.09%",
            CompanyResearchContentV1.ToneV1.POSITIVE,
            Arrays.asList(
                new CompanyInspectorContentV1.KeyValueV1(copy.apply("买价"), "1,367.10"),
                new CompanyInspectorContentV1.KeyValueV1(copy.apply("卖价"), "1,368.30"),
                new CompanyInspectorContentV1.KeyValueV1(copy.apply("价差"), "1.20"),
                new CompanyInspectorContentV1.KeyValueV1(copy.apply("市场时点"), "12:21")),
            copy.apply("进入交易"),
            true,
            () -> actionSink.accept("sxb.workspace:instrument")),
        new CompanyInspectorContentV1.HoldingV1(
            copy.apply("我的持仓"),
            copy.apply("120 股"),
            0.18f,
            Arrays.asList(
                new CompanyInspectorContentV1.KeyValueV1(copy.apply("成本"), "1,260.00"),
                new CompanyInspectorContentV1.KeyValueV1(copy.apply("市值"), "164.12K"),
                new CompanyInspectorContentV1.KeyValueV1(copy.apply("浮盈"), "+12.92K"),
                new CompanyInspectorContentV1.KeyValueV1(copy.apply("月股息"), "184.00")),
            copy.apply("占总股本 0.0012%")),
        new CompanyInspectorContentV1.StatusV1(
            copy.apply("公司状态"),
            copy.apply("正常上市"),
            CompanyResearchContentV1.ToneV1.SUCCESS,
            Arrays.asList(
                new CompanyInspectorContentV1.KeyValueV1(copy.apply("生命周期"), copy.apply("活跃")),
                new CompanyInspectorContentV1.KeyValueV1(
                    copy.apply("总股本"), "10.00M " + copy.apply("股")),
                new CompanyInspectorContentV1.KeyValueV1(copy.apply("上市日期"), "206-03-22"),
                new CompanyInspectorContentV1.KeyValueV1(copy.apply("覆盖市场"), "6"),
                new CompanyInspectorContentV1.KeyValueV1(copy.apply("观察窗口"), "12")),
            copy.apply("数据覆盖"),
            "92.4%",
            0.924f,
            Arrays.asList(
                new CompanyInspectorContentV1.CoverageRowV1(
                    copy.apply("经营数据"), "96%", 0.96f, CompanyResearchContentV1.ToneV1.INFO),
                new CompanyInspectorContentV1.CoverageRowV1(
                    copy.apply("商品价格"), "91%", 0.91f, CompanyResearchContentV1.ToneV1.INFO),
                new CompanyInspectorContentV1.CoverageRowV1(
                    copy.apply("风险事件"), "88%", 0.88f, CompanyResearchContentV1.ToneV1.INFO),
                new CompanyInspectorContentV1.CoverageRowV1(
                    copy.apply("市场覆盖"), "94%", 0.94f, CompanyResearchContentV1.ToneV1.INFO)),
            copy.apply("覆盖明细"),
            newsSectionActive ? "" : copy.apply("查看全部公告"),
            !newsSectionActive,
            newsSectionActive ? null : () -> actionSink.accept("company.research.tab")));
  }
}
