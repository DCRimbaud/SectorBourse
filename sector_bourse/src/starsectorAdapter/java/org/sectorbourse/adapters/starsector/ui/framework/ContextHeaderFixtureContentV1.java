/*
 * 职责：为生产证据场景和离线预览提供各工作区 ContextHeaderContentV1 的唯一共享夹具。
 * 数据流：工作区/历史状态、文案翻译函数与动作出口输出不可变顶部上下文条内容。
 * 不变量：标题、主值、说明、右侧状态、高亮和动作同一来源；不维护第二套布局或命中。
 * 边界：真实运行时 Presenter 仍读取会话快照；这里只供证据场景和预览构造确定性样例。
 * 失败语义：非法翻译函数或动作出口在构造期拒绝；视图负责拒绝非正尺寸。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.PortholeVisualSettingsV1;

/** 顶部上下文信息条唯一夹具；预览只提供翻译函数，不复制任何 Content 分支。 */
public final class ContextHeaderFixtureContentV1 {
  private static final String DEFAULT_COMPANY = "科尔文材料集团";
  private static final String CANDIDATE_COMPANY = "霸主前沿产业集团";

  private ContextHeaderFixtureContentV1() {}

  /** 交易工作区的证券摘要条。 */
  public static ContextHeaderContentV1 trading(
      Function<String, String> copy, Consumer<String> actionSink) {
    Objects.requireNonNull(copy, "copy");
    Objects.requireNonNull(actionSink, "actionSink");
    return ContextHeaderContentV1.builder()
        .leading(copy.apply("科尔文材料集团 - 采矿 - 有机物、矿石"), ContextHeaderContentV1.ToneV1.ACCENT)
        .leadingHighlights(
            new UiTextHighlightV1(
                copy.apply(DEFAULT_COMPANY), PlayerFactionColorPresetV1.PURPLE.displayArgb()))
        .trailing("1367.70", copy.apply("+1.20  +0.09%"), ContextHeaderContentV1.ToneV1.POSITIVE)
        .detail(
            copy.apply("买入 1367.10   卖出 1368.30   价差 1.20   现金余额 824.20K cr"),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            copy.apply("持仓 100   持仓均价 1326.00   风险 健康   保证金比例 184.2%"),
            ContextHeaderContentV1.ToneV1.SUCCESS)
        .action(
            new ContextHeaderContentV1.ActionV1(
                "context-watchlist-toggle",
                copy.apply("移除自选"),
                true,
                false,
                ContextHeaderContentV1.ToneV1.INFO,
                () -> actionSink.accept("sxb.watchlist.toggle")))
        .build();
  }

  /** 行情工作区的广度与领涨/领跌摘要。 */
  public static ContextHeaderContentV1 markets(Function<String, String> copy) {
    Objects.requireNonNull(copy, "copy");
    return ContextHeaderContentV1.builder()
        .leading(copy.apply("行情概览"), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            copy.apply("82 家上市公司"),
            copy.apply("51 上涨 / 27 下跌 / 4 平盘   待历史 0"),
            ContextHeaderContentV1.ToneV1.INFO)
        .detail(
            copy.apply("观察周期 周涨跌   板块表现  消费品 -2.10%   防务 +1.40%"),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            copy.apply("领涨 晶格材料集团 +4.80%   领跌 天工集团 -2.10%"), ContextHeaderContentV1.ToneV1.INFO)
        .detailRightHighlights(
            new UiTextHighlightV1(
                copy.apply("晶格材料集团"), PlayerFactionColorPresetV1.PURPLE.displayArgb()),
            new UiTextHighlightV1(
                copy.apply("天工集团"), PlayerFactionColorPresetV1.BLUE.displayArgb()))
        .build();
  }

  /** 订单活动/历史工作区摘要。 */
  public static ContextHeaderContentV1 orders(boolean history, Function<String, String> copy) {
    Objects.requireNonNull(copy, "copy");
    if (history) {
      return ContextHeaderContentV1.builder()
          .leading(copy.apply("订单管理"), ContextHeaderContentV1.ToneV1.ACCENT)
          .trailing(
              copy.apply("126 笔订单历史"),
              copy.apply("已完成 4 / 已撤销 2 / 已过期 1"),
              ContextHeaderContentV1.ToneV1.INFO)
          .detail(copy.apply("历史订单只读 · 按创建顺序稳定显示"), ContextHeaderContentV1.ToneV1.MUTED)
          .detailRight(copy.apply("风险 健康"), ContextHeaderContentV1.ToneV1.SUCCESS)
          .build();
    }
    return ContextHeaderContentV1.builder()
        .leading(copy.apply("订单管理"), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            copy.apply("7 笔活动委托"), copy.apply("126 笔订单历史"), ContextHeaderContentV1.ToneV1.INFO)
        .detail(
            copy.apply("买入 4   卖出 3   订单预占 12.45K cr   现金余额 824.20K cr"),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(copy.apply("风险 健康"), ContextHeaderContentV1.ToneV1.SUCCESS)
        .build();
  }

  /** 账户工作区的现金、持仓与风险摘要。 */
  public static ContextHeaderContentV1 account(Function<String, String> copy) {
    Objects.requireNonNull(copy, "copy");
    return ContextHeaderContentV1.builder()
        .leading(copy.apply("账户与风险"), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            copy.apply("净资产 1.24M cr"),
            copy.apply("可提 612.40K cr"),
            ContextHeaderContentV1.ToneV1.ACCENT)
        .detail(
            copy.apply("现金余额 824.20K cr   订单预占 12.45K cr   持仓价值 415.80K cr"),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(copy.apply("风险 健康   保证金比例 184.2%"), ContextHeaderContentV1.ToneV1.SUCCESS)
        .build();
  }

  /** 观景台工作区的星系、停泊点与当前观测设置摘要。 */
  public static ContextHeaderContentV1 porthole(Function<String, String> copy) {
    Objects.requireNonNull(copy, "copy");
    return ContextHeaderContentV1.builder()
        .leading(copy.apply("观景台"), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(copy.apply("玛雅苏拉"), "206-03-26 12:21", ContextHeaderContentV1.ToneV1.ACCENT)
        .detail(copy.apply("深锚站 · 本地市场正常交易"), ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            copy.apply("装甲观测 · 边框高光 " + PortholeVisualSettingsV1.DEFAULT_FRAME_GLOW_PERCENT + "%"),
            ContextHeaderContentV1.ToneV1.INFO)
        .build();
  }

  /** 公司研究索引工作区摘要；候选状态走独立分支而不是复用已上市公司数据。 */
  public static ContextHeaderContentV1 company(
      boolean candidate, Function<String, String> copy, Consumer<String> actionSink) {
    Objects.requireNonNull(copy, "copy");
    Objects.requireNonNull(actionSink, "actionSink");
    String companyName = candidate ? CANDIDATE_COMPANY : DEFAULT_COMPANY;
    ContextHeaderContentV1.BuilderV1 builder =
        ContextHeaderContentV1.builder()
            .leading(copy.apply("公司研究 · " + companyName), ContextHeaderContentV1.ToneV1.ACCENT)
            .leadingHighlights(
                new UiTextHighlightV1(
                    copy.apply(companyName), PlayerFactionColorPresetV1.PURPLE.displayArgb()));
    if (candidate) {
      return builder
          .trailing(copy.apply("候选"), copy.apply("当前存档暂无上市标的"), ContextHeaderContentV1.ToneV1.INFO)
          .detail(
              copy.apply("所属势力 霸主   行业 边疆   目录状态 候选 / 产业未覆盖"), ContextHeaderContentV1.ToneV1.MUTED)
          .build();
    }
    return builder
        .trailing(
            copy.apply("最新 1367.70"), copy.apply("+0.09%"), ContextHeaderContentV1.ToneV1.POSITIVE)
        .detail(
            copy.apply("所属势力 霸主   行业 采矿   上市状态 正常   统计周期 12   覆盖市场 6"),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(copy.apply("数据覆盖率 92.4%"), ContextHeaderContentV1.ToneV1.INFO)
        .action(
            new ContextHeaderContentV1.ActionV1(
                "sxb.company.migration.review",
                copy.apply("复核迁移"),
                true,
                false,
                ContextHeaderContentV1.ToneV1.WARNING,
                () -> actionSink.accept("sxb.company.migration.review")))
        .build();
  }

  /** 开发者诊断页的只读摘要条。 */
  public static ContextHeaderContentV1 diagnostics(Function<String, String> copy) {
    Objects.requireNonNull(copy, "copy");
    return ContextHeaderContentV1.builder()
        .leading(copy.apply("系统诊断"), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            copy.apply("系统正常"), copy.apply("保存可用 · 写入已开启"), ContextHeaderContentV1.ToneV1.SUCCESS)
        .detail(
            copy.apply("82 家上市公司   7 笔活动委托   4 持仓批次   风险 健康"), ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(copy.apply("日志与导出可用"), ContextHeaderContentV1.ToneV1.INFO)
        .build();
  }
}
