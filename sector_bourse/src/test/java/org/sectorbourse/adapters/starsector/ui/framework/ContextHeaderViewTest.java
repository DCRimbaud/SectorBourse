/*
 * 测试职责：验证共享顶部上下文条的两行安全区、长文案省略、动作命中、键盘激活、裁剪和原地更新。
 * 边界：只使用记录绘制上下文与确定性文案，不启动游戏、不读取真实字体、运行时或正式存档。
 * 失败诊断：先检查文本边界是否落在信息条内且互不重叠，再检查动作按钮状态和裁剪配对。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ContextHeaderViewTest {
  @Test
  void sharedHeaderPaintsTwoRowsWithoutOverlapAndPreservesActionHitTarget() {
    AtomicInteger activations = new AtomicInteger();
    ContextHeaderContentV1 content =
        sampleContent(
            "奇科莫兹托克军械集团 - 重工 - 补给、重型机械",
            "91.18",
            "+0.08  +0.09%",
            "买入 91.14  卖出 91.22  价差 0.08  当日区间 91.08 - 91.74  可用 824,200 cr",
            "持仓 100  成本 88.40  +318.00",
            action("watchlist", "移除自选", true, activations));
    ContextHeaderViewV1 view = new ContextHeaderViewV1(1000, 52, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1000f, 52f), context);
    root.paint(context);

    List<UiRect> bounds = view.textBounds();
    assertEquals(5, bounds.size());
    assertNoOverlap(bounds);
    for (UiRect text : bounds) {
      assertInside(view.bounds(), text);
    }
    Button action = view.actionButton();
    assertTrue(action.bounds().isPositive());
    assertTrue(action.bounds().height() >= 24f);
    assertInside(view.bounds(), action.bounds());
    for (UiRect text : bounds) {
      assertFalse(overlaps(action.bounds(), text));
    }
    assertFalse(context.texts().isEmpty());
    assertTrue(
        context.texts().stream()
            .anyMatch(value -> value.startsWith("移除自选:") && value.endsWith(":CENTER")));
    assertFalse(context.fills().isEmpty());
    // 浅色扁平主题不再在抬头组件内部叠加玻璃高光/装饰线。
    assertTrue(context.lines().isEmpty());
    assertEquals(context.pushedClips().size(), context.popCount());

    float centerX = action.bounds().x() + action.bounds().width() * 0.5f;
    float centerY = action.bounds().y() + action.bounds().height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(centerX, centerY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(centerX, centerY, 0)));
    assertEquals(1, activations.get());
    root.requestFocus(action);
    assertTrue(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_SPACE, 0)));
    assertEquals(2, activations.get());
  }

  @Test
  void narrowLongCopyTruncatesInsideSafeRowsAndDisabledActionStaysInert() {
    AtomicInteger activations = new AtomicInteger();
    ContextHeaderContentV1 content =
        sampleContent(
            "超长公司名称与 Long English company descriptor for context header clipping",
            "1,024,800.1234",
            "+12.34%  +0.88  very long secondary value",
            "超长中文说明与 Long body copy for the second safe row without any overlap",
            "Long right-side status for clipping",
            action("watchlist", "加入自选", false, activations));
    ContextHeaderViewV1 view = new ContextHeaderViewV1(360, 52, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(360f, 52f), context);
    root.paint(context);

    assertEquals(5, view.textBounds().size());
    assertNoOverlap(view.textBounds());
    for (UiRect text : view.textBounds()) {
      assertInside(view.bounds(), text);
    }
    assertTrue(context.texts().stream().anyMatch(value -> value.contains("...:")));
    assertEquals(context.pushedClips().size(), context.popCount());

    Button action = view.actionButton();
    assertFalse(action.isEnabled());
    root.requestFocus(action);
    assertFalse(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_SPACE, 0)));
    assertFalse(root.dispatchInput(UiInputEventV1.keyDown(UiInputEventV1.KEY_ENTER, 0)));
    assertEquals(0, activations.get());
  }

  @Test
  void updateContentKeepsRetainedTreeAndRejectsActionIdentityChange() {
    AtomicInteger activations = new AtomicInteger();
    ContextHeaderContentV1 initial =
        sampleContent(
            "初始标题",
            "91.18",
            "+0.08",
            "初始说明",
            "初始状态",
            action("watchlist", "加入自选", true, activations));
    ContextHeaderViewV1 view = new ContextHeaderViewV1(760, 52, initial);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(760f, 52f), context);
    root.paint(context);
    Button original = view.actionButton();

    ContextHeaderContentV1 updated =
        sampleContent(
            "更新后的公司名称",
            "92.40",
            "+1.30  +1.43%",
            "更新后的买入卖出与现金说明",
            "更新后的持仓状态",
            action("watchlist", "移除自选", true, activations));
    assertTrue(view.updateContent(updated));
    assertEquals("移除自选", view.actionButton().label());
    assertSame(original, view.actionButton());
    root.layout(UiRect.viewport(760f, 52f), context);
    UiFrameworkTestSupport.RecordingRenderContext repaint =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(repaint);
    assertTrue(repaint.texts().stream().anyMatch(value -> value.contains("更新后的公司名称")));
    assertTrue(repaint.texts().stream().anyMatch(value -> value.contains("92.40")));

    ContextHeaderContentV1 otherAction =
        sampleContent("不应采纳", "0", "", "", "", action("other-action", "其他动作", true, activations));
    assertFalse(view.updateContent(otherAction));
    UiFrameworkTestSupport.RecordingRenderContext unchanged =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(unchanged);
    assertTrue(unchanged.texts().stream().anyMatch(value -> value.contains("更新后的公司名称")));
    assertFalse(unchanged.texts().stream().anyMatch(value -> value.contains("不应采纳")));
  }

  private static ContextHeaderContentV1 sampleContent(
      String leading,
      String value,
      String meta,
      String detail,
      String right,
      ContextHeaderContentV1.ActionV1 action) {
    return ContextHeaderContentV1.builder()
        .leading(leading, ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(value, meta, ContextHeaderContentV1.ToneV1.POSITIVE)
        .detail(detail, ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(right, ContextHeaderContentV1.ToneV1.INFO)
        .action(action)
        .build();
  }

  private static ContextHeaderContentV1.ActionV1 action(
      String id, String label, boolean enabled, AtomicInteger activations) {
    return new ContextHeaderContentV1.ActionV1(
        id,
        label,
        enabled,
        false,
        ContextHeaderContentV1.ToneV1.INFO,
        activations::incrementAndGet);
  }

  private static void assertNoOverlap(List<UiRect> bounds) {
    for (int left = 0; left < bounds.size(); left++) {
      for (int right = left + 1; right < bounds.size(); right++) {
        assertFalse(
            overlaps(bounds.get(left), bounds.get(right)),
            "header text overlaps: " + bounds.get(left) + " / " + bounds.get(right));
      }
    }
  }

  private static boolean overlaps(UiRect left, UiRect right) {
    return left.x() < right.right()
        && right.x() < left.right()
        && left.y() < right.bottom()
        && right.y() < left.bottom();
  }

  private static void assertInside(UiRect outer, UiRect inner) {
    assertTrue(inner.x() >= outer.x() - 0.01f);
    assertTrue(inner.y() >= outer.y() - 0.01f);
    assertTrue(inner.right() <= outer.right() + 0.01f);
    assertTrue(inner.bottom() <= outer.bottom() + 0.01f);
  }
}
