/*
 * 测试职责：锁定回报率等紧凑读数的数值分段使用指定语义色，标签保持弱化色。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class TradingFormInlineTextTest {
  @Test
  void positiveAndNegativeNumericSpansPaintWithSemanticTones() {
    UiTheme.resetActiveDirectionConvention();
    UiTheme theme = UiTheme.defaults();
    TradingFormContentV1 content =
        new TradingFormContentV1(
            Arrays.<TradingFormContentV1.BlockV1>asList(
                TradingFormContentV1.inlineText(
                    "return",
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    UiTextAlignment.LEFT,
                    TradingFormContentV1.span("回报率 ", TradingFormContentV1.ToneV1.MUTED),
                    TradingFormContentV1.span("+0.03%", TradingFormContentV1.ToneV1.POSITIVE)),
                TradingFormContentV1.inlineText(
                    "return-down",
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    UiTextAlignment.LEFT,
                    TradingFormContentV1.span("-0.02%", TradingFormContentV1.ToneV1.NEGATIVE))));
    TradingFormViewV1 view = new TradingFormViewV1(content, 0, 0);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(theme, 0L);
    root.layout(UiRect.viewport(300f, 80f), context);
    root.paint(context);

    String muted = Integer.toHexString(TradingFormContentV1.ToneV1.MUTED.argb());
    String positive = Integer.toHexString(TradingFormContentV1.ToneV1.POSITIVE.argb());
    String negative = Integer.toHexString(TradingFormContentV1.ToneV1.NEGATIVE.argb());
    assertTrue(
        context.texts().stream()
            .anyMatch(text -> text.startsWith("回报率 ") && text.contains(":" + muted + ":")));
    assertTrue(
        context.texts().stream()
            .anyMatch(text -> text.startsWith("+0.03%") && text.contains(":" + positive + ":")));
    assertTrue(
        context.texts().stream()
            .anyMatch(text -> text.startsWith("-0.02%") && text.contains(":" + negative + ":")));
  }
}
