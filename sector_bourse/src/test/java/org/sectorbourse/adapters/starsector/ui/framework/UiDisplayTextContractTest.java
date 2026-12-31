/*
 * 测试职责：验证文本排版和两条 rail 在语言切换时先取完整显示文本，再按像素宽度换行或省略。
 * 边界：只使用记录绘制上下文和确定性内容，不启动游戏、不读取正式存档。
 * 失败诊断：若出现中文残片或英文未从首词开始，检查 UiTextMeasureContext.displayText 是否早于裁剪调用。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class UiDisplayTextContractTest {
  @Test
  void sharedSingleLineFitUsesDisplayTextAndKeepsSurrogatePairsIntact() {
    Map<String, String> display = new HashMap<String, String>();
    display.put("原始标签😀", "EN😀LongLabel");
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults(), display);

    String fitted = UiSingleLineTextFitV1.fit(context, "原始标签😀", "body", 56f);

    assertTrue(fitted.startsWith("EN😀"), fitted);
    assertTrue(fitted.endsWith("..."), fitted);
    for (int index = 0; index < fitted.length(); index++) {
      char value = fitted.charAt(index);
      if (Character.isHighSurrogate(value)) {
        assertTrue(
            index + 1 < fitted.length() && Character.isLowSurrogate(fitted.charAt(index + 1)));
        index++;
      } else {
        assertFalse(Character.isLowSurrogate(value), "isolated low surrogate in " + fitted);
      }
    }
    assertEquals("", UiSingleLineTextFitV1.fit(context, "原始标签😀", "body", 5f));
  }

  @Test
  void highlightedTextTranslatesWholeLineAndMatchBeforeSplitting() {
    Map<String, String> display = new HashMap<String, String>();
    display.put("科尔文材料集团 应收", "Corvin Materials receivable");
    display.put("科尔文材料集团", "Corvin Materials");
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults(), display);

    UiHighlightedTextV1.draw(
        context,
        "科尔文材料集团 应收",
        UiRect.of(0f, 0f, 260f, 18f),
        "body",
        0xff010203,
        1f,
        UiTextAlignment.LEFT,
        "科尔文材料集团",
        0xffaabbcc);

    assertEquals(2, context.texts().size(), context.texts().toString());
    assertTrue(context.texts().get(0).startsWith("Corvin Materials:"), context.texts().get(0));
    int expectedHighlight =
        UiTheme.defaults().colors().readableText(0xffaabbcc, UiTheme.defaults().colors().surface());
    assertTrue(
        context.texts().get(0).contains(":" + Integer.toHexString(expectedHighlight) + ":"),
        context.texts().get(0));
    assertTrue(context.texts().get(1).startsWith(" receivable:"), context.texts().get(1));
    assertTrue(context.texts().get(1).contains(":ff010203:"), context.texts().get(1));
  }

  @Test
  void textLayoutEngineTranslatesWholeTextBeforeSingleLineEllipsis() {
    Map<String, String> display = new HashMap<String, String>();
    display.put("原始中文公司名称", "Primary English Company Name");
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults(), display);

    UiTextLayoutV1 layout =
        UiTextLayoutEngineV1.layout(
            "原始中文公司名称", UiTextStyle.singleLine("body", 16).ellipsize(true), 96, context);

    assertTrue(layout.truncated());
    assertEquals(1, layout.lines().size());
    assertTrue(layout.lines().get(0).startsWith("Primary"), layout.lines().get(0));
    assertTrue(layout.lines().get(0).endsWith("..."), layout.lines().get(0));
    assertFalse(layout.lines().get(0).contains("原"));
  }

  @Test
  void companyRailUsesTranslatedDisplayTextBeforeEllipsis() {
    Map<String, String> display = new HashMap<String, String>();
    display.put("超长中文公司名称", "Primary English Company Name");
    CompanyRailContentV1 content =
        CompanyRailContentV1.builder()
            .title("公司列表")
            .columns("公司", "状态")
            .search(search())
            .rows(
                Collections.singletonList(
                    new CompanyRailContentV1.RowV1(
                        "row-a",
                        "超长中文公司名称",
                        "正常",
                        CompanyRailContentV1.ToneV1.POSITIVE,
                        false,
                        () -> {})))
            .emptyMessage("没有公司")
            .build();
    CompanyRailViewV1 view = new CompanyRailViewV1(220, 300, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults(), display);

    root.layout(UiRect.viewport(220f, 300f), context);
    root.paint(context);

    assertTrue(
        context.texts().stream()
            .anyMatch(value -> value.startsWith("Primary English") && value.contains("...:")),
        context.texts().toString());
    assertFalse(context.texts().stream().anyMatch(value -> value.startsWith("超长")));
  }

  @Test
  void marketRailUsesTranslatedDisplayTextBeforeEllipsis() {
    Map<String, String> display = new HashMap<String, String>();
    display.put("超长中文行情名称", "Primary English Market Instrument Name");
    MarketRailContentV1 content =
        MarketRailContentV1.builder()
            .title("自选行情")
            .columns("公司", "最新", "周涨跌")
            .rows(
                Collections.singletonList(
                    new MarketRailContentV1.RowV1(
                        "row-a",
                        "超长中文行情名称",
                        "1367.70",
                        "霸主 · CMG",
                        "+1.20%",
                        MarketRailContentV1.ToneV1.POSITIVE,
                        "股票",
                        MarketRailContentV1.ToneV1.ACCENT,
                        false,
                        false,
                        () -> {},
                        () -> {})))
            .emptyMessage("没有行情")
            .build();
    MarketRailViewV1 view = new MarketRailViewV1(220, 300, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults(), display);

    root.layout(UiRect.viewport(220f, 300f), context);
    root.paint(context);

    assertTrue(
        context.texts().stream()
            .anyMatch(value -> value.startsWith("Primary English") && value.contains("...:")),
        context.texts().toString());
    assertFalse(context.texts().stream().anyMatch(value -> value.startsWith("超长")));
  }

  private static CompanyRailContentV1.SearchV1 search() {
    return new CompanyRailContentV1.SearchV1(
        "search", "", "搜索", "查找", true, () -> {}, ignored -> {}, ignored -> {}, () -> {});
  }
}
