/*
 * 测试职责：锁定交易表单的 4px 步进、固定标签列、步进按钮宽度和输入/按钮列线。
 * 失败诊断：先检查 metrics 常量，再检查 retained bounds 的 x 对齐与 gap。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;

class TradingFormAlignmentTest {
  private static final TradingFormContentV1.TextInputListenerV1 NO_OP_INPUT_LISTENER =
      new TradingFormContentV1.TextInputListenerV1() {
        @Override
        public void changed(String value) {
          return;
        }
      };

  @Test
  void metricsSnapToFixedFourPixelStep() {
    assertEquals(0, TradingWorkstationMetricsV1.snap(0));
    assertEquals(4, TradingWorkstationMetricsV1.snap(3));
    assertEquals(4, TradingWorkstationMetricsV1.snap(5));
    assertEquals(8, TradingWorkstationMetricsV1.snap(6));
    assertEquals(12, TradingWorkstationMetricsV1.snap(10));
    assertEquals(28, TradingWorkstationMetricsV1.CONTROL_HEIGHT);
    assertEquals(28, TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH);
    assertEquals(48, TradingWorkstationMetricsV1.FORM_LABEL_WIDTH);
  }

  @Test
  void fixedLabelAndStepperColumnsShareExactVerticalGridLines() {
    TradingFormContentV1 content =
        new TradingFormContentV1(
            Arrays.asList(
                TradingFormContentV1.row(
                    TradingWorkstationMetricsV1.CONTROL_HEIGHT,
                    TradingWorkstationMetricsV1.SPACE_IN_CONTROL,
                    TradingFormContentV1.textCell(
                            TradingFormContentV1.TextRoleV1.CAPTION,
                            TradingFormContentV1.ToneV1.MUTED,
                            "类型",
                            1f,
                            36,
                            UiTextAlignment.LEFT)
                        .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
                    TradingFormContentV1.buttonCell(
                        action("market", "市价"), 1f, TradingWorkstationMetricsV1.INPUT_MIN_WIDTH)),
                TradingFormContentV1.row(
                    TradingWorkstationMetricsV1.CONTROL_HEIGHT,
                    TradingWorkstationMetricsV1.SPACE_IN_CONTROL,
                    TradingFormContentV1.textCell(
                            TradingFormContentV1.TextRoleV1.CAPTION,
                            TradingFormContentV1.ToneV1.MUTED,
                            "数量",
                            1f,
                            36,
                            UiTextAlignment.LEFT)
                        .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
                    TradingFormContentV1.buttonCell(
                            action("minus", "-"), 1f, TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                        .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH),
                    TradingFormContentV1.textFieldCell(
                        new TradingFormContentV1.TextInputSpecV1(
                            "qty",
                            "100",
                            "0",
                            TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                            true,
                            NO_OP_INPUT_LISTENER,
                            null),
                        3f,
                        TradingWorkstationMetricsV1.INPUT_MIN_WIDTH),
                    TradingFormContentV1.buttonCell(
                            action("plus", "+"), 1f, TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                        .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH))));
    TradingFormViewV1 view =
        new TradingFormViewV1(
            content,
            TradingWorkstationMetricsV1.SPACE_BETWEEN_GROUPS,
            TradingWorkstationMetricsV1.SPACE_IN_CONTROL);
    UiRoot root = new UiRoot(view);
    root.layout(UiRect.viewport(400f, 120f));

    Button market = view.action("market");
    Button minus = view.action("minus");
    Button plus = view.action("plus");
    TradingTextFieldV1 qty = view.textField("qty");

    assertEquals(
        Math.round(market.bounds().x()),
        Math.round(minus.bounds().x()),
        "type and quantity controls must share the same control-column x");
    assertEquals(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH, Math.round(minus.bounds().width()));
    assertEquals(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH, Math.round(plus.bounds().width()));
    assertEquals(
        TradingWorkstationMetricsV1.SPACE_IN_CONTROL,
        Math.round(qty.bounds().x() - minus.bounds().right()));
    assertEquals(
        TradingWorkstationMetricsV1.SPACE_IN_CONTROL,
        Math.round(plus.bounds().x() - qty.bounds().right()));
  }

  @Test
  void groupedPanelPreservesLookupGridAndPaintsBladeChrome() {
    TradingFormContentV1 content =
        new TradingFormContentV1(
            Arrays.<TradingFormContentV1.BlockV1>asList(
                TradingFormContentV1.group(
                    "setup",
                    TradingFormContentV1.ToneV1.INFO,
                    TradingFormContentV1.row(
                        TradingWorkstationMetricsV1.CONTROL_HEIGHT,
                        TradingWorkstationMetricsV1.SPACE_IN_CONTROL,
                        TradingFormContentV1.textCell(
                                TradingFormContentV1.TextRoleV1.CAPTION,
                                TradingFormContentV1.ToneV1.MUTED,
                                "类型",
                                0.8f,
                                36,
                                UiTextAlignment.LEFT)
                            .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
                        TradingFormContentV1.buttonCell(
                            action("group-market", "市价"),
                            1f,
                            TradingWorkstationMetricsV1.INPUT_MIN_WIDTH)),
                    TradingFormContentV1.row(
                        32,
                        TradingWorkstationMetricsV1.SPACE_IN_CONTROL,
                        TradingFormContentV1.textFieldCell(
                            new TradingFormContentV1.TextInputSpecV1(
                                "group-quantity",
                                "100",
                                "0",
                                TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                                true,
                                NO_OP_INPUT_LISTENER,
                                null),
                            1f,
                            TradingWorkstationMetricsV1.INPUT_MIN_WIDTH)))));
    TradingFormViewV1 view =
        new TradingFormViewV1(
            content,
            TradingWorkstationMetricsV1.SPACE_BETWEEN_GROUPS,
            TradingWorkstationMetricsV1.SPACE_IN_GROUP);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(360f, 180f), context);
    root.paint(context);

    Button market = view.action("group-market");
    TradingTextFieldV1 quantity = view.textField("group-quantity");
    UiNode group = ((UiContainer) view.children().get(0)).children().get(0);
    assertTrue(market.bounds().isPositive());
    assertTrue(quantity.bounds().isPositive());
    assertEquals("100", quantity.text());
    assertEquals(
        group.bounds().x()
            + 8f
            + TradingWorkstationMetricsV1.FORM_LABEL_WIDTH
            + TradingWorkstationMetricsV1.SPACE_IN_CONTROL,
        market.bounds().x(),
        0.01f);
    assertFalse(context.fills().isEmpty());
    // 浅色扁平主题的表单组只用填充和 1px 描边表达层级，不再叠加高光线段。
    assertTrue(context.lines().isEmpty());
    assertEquals(context.pushedClips().size(), context.popCount());
  }

  private static TradingFormContentV1.ActionV1 action(String id, String label) {
    return new TradingFormContentV1.ActionV1(
        id,
        label,
        true,
        false,
        TradingFormContentV1.ToneV1.ACCENT,
        () -> {
          return;
        });
  }
}
