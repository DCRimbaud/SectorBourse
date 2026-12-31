/*
 * 职责：为开发者诊断主区与右侧操作面板提供生产证据场景和离线预览共用的唯一 Content 夹具。
 * 数据流：文案翻译函数、动作出口与测试工具开关输出只读诊断块和带真实动作的 TradingFormContentV1。
 * 不变量：主区诊断事实与右侧动作使用同一文案口径；所有按钮 ID 都属于生产数据链注册表，禁止未登记前缀。
 * 边界：只描述确定性离线样例，不读取运行时诊断或真实存档；生产 Presenter 仍由会话事实构造真实页面。
 * 失败语义：空翻译函数或动作出口立即拒绝；测试工具关闭时不产生任何验收动作节点。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/** 开发者诊断页的唯一共享夹具。 */
public final class DiagnosticsFixtureContentV1 {
  private DiagnosticsFixtureContentV1() {}

  /** 构造诊断主区只读数据块；预览传翻译函数，生产证据传恒等函数。 */
  public static ReadOnlyDataContentV1 page(Function<String, String> copy) {
    Objects.requireNonNull(copy, "copy");
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "运行状态",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "会话编号 00000041   日 240  市场时点 0   数据 已提交",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "最近读取失败 系统正常",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "持久化",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.SUCCESS,
            "状态 ACTIVE  允许写入 可写  映射身份 映射稳定",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "市场健康",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "上市 51   停牌 27   退市 4   结算 0   其他 0",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            "持仓批次 4   活动委托 7",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "风险与订单事件",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.SUCCESS,
            "当前风险 健康",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.WARNING,
            "市场点 240   风险   警告   风险预警",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "市场点 240   订单   信息   活动中",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "市场点 240   市场   信息   已暂停 · 暂停交易   深锚资源系统",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "市场点 240   风险   信息   无风险敞口",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            "NPC 归因诊断",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "上下文  日期 206-03-14  活动 3  已显示 3",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.INFO,
            "模型时点  散户 +0.12%  机构 -0.04%  势力 +0.08%  来源 3  压力 0.02%",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.POSITIVE,
            "驱动  市场恢复  深锚站 / 食品  206-03-13  来源压力 +0.02%  原值 +0.02%  权重 1x",
            copy));
    blocks.add(
        text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.NEGATIVE,
            "驱动  市场压力  风蚀中枢 / 燃料  206-03-13  来源压力 -0.014%  原值 -0.014%  权重 1x",
            copy));
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  /**
   * 构造诊断右侧操作面板。
   *
   * @param copy 展示文案翻译函数
   * @param actionSink 稳定动作出口，所有按钮均路由到真实生产 ID
   * @param testTools 是否包含只在开发者测试工具开启时出现的验收动作
   */
  public static TradingFormContentV1 side(
      Function<String, String> copy, Consumer<String> actionSink, boolean testTools) {
    Objects.requireNonNull(copy, "copy");
    Objects.requireNonNull(actionSink, "actionSink");
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            copy.apply("诊断操作")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.MUTED,
            copy.apply("状态详情集中在主区；这里提供迁移复核、导出和验收动作。")));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.buttonCell(
                action(
                    "sxb.diagnostic.export",
                    "导出诊断",
                    TradingFormContentV1.ToneV1.INFO,
                    copy,
                    actionSink),
                1f,
                120)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.buttonCell(
                action(
                    "sxb.company.migration.review",
                    "公司身份迁移",
                    TradingFormContentV1.ToneV1.INFO,
                    copy,
                    actionSink),
                1f,
                120)));
    if (testTools) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.MUTED,
              copy.apply("验收操作")));
      blocks.add(
          TradingFormContentV1.row(
              30,
              4,
              TradingFormContentV1.buttonCell(
                  action(
                      "sxb.test:scenario-1",
                      "运行完整验收",
                      TradingFormContentV1.ToneV1.INFO,
                      copy,
                      actionSink),
                  1f,
                  120)));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              copy.apply("不启动游戏、不修改存档。")));
    }
    return new TradingFormContentV1(blocks);
  }

  private static ReadOnlyDataContentV1.TextV1 text(
      ReadOnlyDataContentV1.TextRoleV1 role,
      ReadOnlyDataContentV1.ToneV1 tone,
      String value,
      Function<String, String> copy) {
    return ReadOnlyDataContentV1.text(role, tone, copy.apply(value));
  }

  private static TradingFormContentV1.ActionV1 action(
      String id,
      String label,
      TradingFormContentV1.ToneV1 tone,
      Function<String, String> copy,
      Consumer<String> actionSink) {
    return new TradingFormContentV1.ActionV1(
        id, copy.apply(label), true, false, tone, () -> actionSink.accept(id));
  }
}
