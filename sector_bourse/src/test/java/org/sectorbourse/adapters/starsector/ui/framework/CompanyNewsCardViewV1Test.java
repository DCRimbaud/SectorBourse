/*
 * 测试职责：验证公司新闻卡片完整绘制标题和长正文，并由真实换行结果撑开卡片高度。
 * 失败诊断：文本记录缺失说明卡片没有接入滚动正文列；卡片高度不足说明测量仍按固定行数截断。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class CompanyNewsCardViewV1Test {
  @Test
  void longNewsBodyWrapsAndGrowsCardWithoutUsingFixedTruncation() {
    String title = "科尔文材料集团第一季度经营快报：盈利";
    String body =
        "公司目前覆盖 6 个市场，整体数据覆盖率 92.4%。经营收入保持增长，资产基础与总股本数据已更新。"
            + "本报告为未审计的当前投影快照，后续仍需结合成交、产能和现金流数据继续核验。";
    CompanyResearchContentV1 content =
        new CompanyResearchContentV1(
            Arrays.asList("概览", "资讯"),
            1,
            Collections.<CompanyResearchContentV1.BlockV1>singletonList(
                CompanyResearchContentV1.newsFeed(
                    Collections.singletonList(
                        new CompanyResearchContentV1.NewsCardV1(
                            "report-q1",
                            "206-03-26",
                            "经营报告",
                            title,
                            body,
                            "206 年第一季度",
                            "盈利",
                            CompanyResearchContentV1.ToneV1.POSITIVE)))),
            null);
    CompanyResearchViewV1 view =
        new CompanyResearchViewV1(
            760,
            520,
            content,
            ignored -> {
              return;
            });
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(760, 520), context);
    root.paint(context);

    assertTrue(
        context.texts().stream().anyMatch(value -> value.startsWith(title + ":")),
        "news title must be painted");
    long bodyLines =
        context.texts().stream()
            .filter(value -> value.contains("公司目前覆盖") || value.contains("本报告为未审计"))
            .count();
    assertTrue(bodyLines >= 1, "long news body must be painted");
    assertTrue(
        view.scrollView().contentHeight() >= 120,
        "wrapped news body must contribute real card height");
  }

  @Test
  void newsBodyUsesSemanticAndCompanyHighlightsWithoutChangingWrappedText() {
    List<CompanyResearchContentV1.NewsHighlightV1> highlights =
        Arrays.asList(
            new CompanyResearchContentV1.NewsHighlightV1("Corvin Materials", 0xff7c3aed),
            new CompanyResearchContentV1.NewsHighlightV1(
                "Deep Anchor", CompanyResearchContentV1.ToneV1.INFO),
            new CompanyResearchContentV1.NewsHighlightV1(
                "Bullish", CompanyResearchContentV1.ToneV1.POSITIVE),
            new CompanyResearchContentV1.NewsHighlightV1(
                "+1.25%", CompanyResearchContentV1.ToneV1.POSITIVE));
    CompanyResearchContentV1 content =
        new CompanyResearchContentV1(
            Arrays.asList("概览", "资讯"),
            1,
            Collections.<CompanyResearchContentV1.BlockV1>singletonList(
                CompanyResearchContentV1.newsFeed(
                    Collections.singletonList(
                        new CompanyResearchContentV1.NewsCardV1(
                            "signal-highlight",
                            "206-03-26",
                            "风险",
                            "Corvin Materials under watch",
                            "Corvin Materials operates in Deep Anchor. Current view is Bullish at"
                                + " +1.25%.",
                            "Deep Anchor",
                            "Bullish +1.25%",
                            CompanyResearchContentV1.ToneV1.POSITIVE,
                            highlights)))),
            null);
    CompanyResearchViewV1 view =
        new CompanyResearchViewV1(
            760,
            520,
            content,
            ignored -> {
              return;
            });
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(760, 520), context);
    root.paint(context);

    // RecordingRenderContext 按“文本:边界:字体:颜色:透明度:对齐”记录每段绘制；
    // 高亮启用后正文会被拆成多个真实片段，因此必须检查拼接后的可见内容与片段颜色，
    // 不能再用整段字符串相等来误判为未绘制。
    String painted = String.join("\n", context.texts());
    assertTrue(painted.contains("Corvin Materials"));
    assertTrue(painted.contains("Deep Anchor"));
    assertTrue(painted.contains("Bullish"));
    assertTrue(painted.contains("+1.25%"));
    assertTrue(
        context.texts().stream()
            .anyMatch(
                value ->
                    value.startsWith("Corvin Materials:")
                        && value.contains(":" + Integer.toHexString(0xff7c3aed) + ":")));
    UiTheme.Colors colors = UiTheme.defaults().colors();
    assertTrue(
        context.texts().stream()
            .anyMatch(
                value ->
                    value.startsWith("Deep Anchor:")
                        && value.contains(":" + Integer.toHexString(colors.info()) + ":")));
    assertTrue(
        context.texts().stream()
            .anyMatch(
                value ->
                    value.startsWith("Bullish:")
                        && value.contains(":" + Integer.toHexString(colors.positive()) + ":")));
  }
}
