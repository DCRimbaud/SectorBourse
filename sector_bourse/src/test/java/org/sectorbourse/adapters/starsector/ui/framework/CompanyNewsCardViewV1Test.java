/*
 * 测试职责：验证公司新闻卡片完整绘制标题和长正文，并由真实换行结果撑开卡片高度。
 * 失败诊断：文本记录缺失说明卡片没有接入滚动正文列；卡片高度不足说明测量仍按固定行数截断。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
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
}
