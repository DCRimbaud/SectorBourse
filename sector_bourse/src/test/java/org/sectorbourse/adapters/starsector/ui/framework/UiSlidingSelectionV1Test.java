/*
 * 测试职责：锁定单选页签的选中高亮在连续帧中从旧项滑到新项，并在结束后精确贴齐。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class UiSlidingSelectionV1Test {
  @Test
  void tabsSelectionPillSlidesAcrossFramesAndSettlesOnTarget() {
    UiTheme.resetActiveDirectionConvention();
    UiTheme theme = UiTheme.defaults();
    Tabs tabs =
        new Tabs(
            UiStyle.fixed(240, 34).padding(4),
            Arrays.asList("A", "B"),
            UiTextStyle.singleLine("default", 14),
            0xffffffff,
            theme.colors().mutedText(),
            0,
            ignored -> noOp());
    UiRoot root = new UiRoot(tabs);
    UiRect viewport = UiRect.viewport(240f, 34f);
    UiFrameworkTestSupport.RecordingRenderContext startContext =
        new UiFrameworkTestSupport.RecordingRenderContext(theme, 0L);
    root.layout(viewport, startContext);
    root.paint(startContext);
    UiRect startPill = lastFill(startContext);

    tabs.selectSilently(1);
    UiFrameworkTestSupport.RecordingRenderContext clickContext =
        new UiFrameworkTestSupport.RecordingRenderContext(theme, 100_000_000L);
    root.paint(clickContext);
    UiRect clickPill = lastFill(clickContext);

    UiFrameworkTestSupport.RecordingRenderContext middleContext =
        new UiFrameworkTestSupport.RecordingRenderContext(theme, 130_000_000L);
    root.paint(middleContext);
    UiRect middlePill = lastFill(middleContext);

    UiFrameworkTestSupport.RecordingRenderContext doneContext =
        new UiFrameworkTestSupport.RecordingRenderContext(theme, 400_000_000L);
    root.paint(doneContext);
    UiRect donePill = lastFill(doneContext);

    assertEquals(startPill.x(), clickPill.x(), 0.01f);
    assertTrue(middlePill.x() > startPill.x() + 20f);
    assertTrue(middlePill.x() < donePill.x() - 20f);
    assertEquals(122f, donePill.x(), 0.01f);
  }

  private static UiRect lastFill(UiFrameworkTestSupport.RecordingRenderContext context) {
    List<UiRect> fills = context.fillBounds();
    // 选中块由 fillArmorControl 依次提交外圈、压暗倒角、受光倒角、暗槽和面层五块实心多边形；
    // 取本组第一块（倒数第五块）才是动画位置的真实外轮廓，不能误取缩进后的倒角或面层。
    return fills.get(fills.size() - 5);
  }

  private static void noOp() {
    return;
  }
}
