/*
 * 测试职责：验证可停留悬停卡的延迟显示、两秒锁定、安全走廊、离开延迟、手动关闭及非模态层策略。
 * 失败诊断：精确检查每个时间边界和命中区域，避免计时器漂移或外部点击误关闭浮窗。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class UiHoverCardControllerV1Test {
  private static final UiRect ANCHOR = UiRect.of(20f, 20f, 90f, 32f);
  private static final UiRect CARD = UiRect.of(280f, 20f, 220f, 120f);

  @Test
  void showsAfterDelayAndLocksAfterTwoSecondsOfContinuousPresence() {
    UiHoverCardControllerV1 controller = new UiHoverCardControllerV1();
    controller.anchorEntered(0L);
    assertFalse(controller.isOpen(100_000_000L));
    controller.pointerMoved(40f, 30f, ANCHOR, CARD, 100_000_000L);

    assertFalse(controller.isOpen(449_000_000L));
    assertTrue(controller.isOpen(450_000_000L));
    assertEquals(0.5f, controller.lockProgress(1_000_000_000L), 0.001f);
    assertFalse(controller.isLocked(1_999_000_000L));
    assertTrue(controller.isLocked(2_000_000_000L));
    assertEquals(1f, controller.lockProgress(2_500_000_000L), 0.001f);
  }

  @Test
  void safeCorridorKeepsCardOpenWhilePointerMovesTowardIt() {
    UiHoverCardControllerV1 controller = new UiHoverCardControllerV1();
    controller.pointerMoved(40f, 30f, ANCHOR, CARD, 0L);
    controller.advance(500_000_000L);
    assertTrue(controller.isOpen(500_000_000L));

    float corridorX = (ANCHOR.right() + CARD.x()) * 0.5f;
    float corridorY = ANCHOR.y() + ANCHOR.height() * 0.5f;
    assertTrue(UiHoverCardControllerV1.insideSafeCorridor(corridorX, corridorY, ANCHOR, CARD));
    controller.pointerMoved(corridorX, corridorY, ANCHOR, CARD, 700_000_000L);
    controller.advance(900_000_000L);
    assertTrue(controller.isOpen(900_000_000L));

    controller.pointerMoved(320f, 60f, ANCHOR, CARD, 1_000_000_000L);
    controller.advance(2_000_000_000L);
    assertTrue(controller.isLocked(2_000_000_000L));
    assertFalse(UiHoverCardControllerV1.insideSafeCorridor(500f, 500f, ANCHOR, CARD));
  }

  @Test
  void unlockedCardUsesCloseDelayWhileLockedCardStaysUntilDismissed() {
    UiHoverCardControllerV1 controller = new UiHoverCardControllerV1();
    controller.pointerMoved(40f, 30f, ANCHOR, CARD, 0L);
    controller.advance(500_000_000L);
    controller.pointerMoved(600f, 500f, ANCHOR, CARD, 600_000_000L);
    assertTrue(controller.isOpen(700_000_000L));
    assertFalse(controller.isOpen(820_000_000L));

    controller.pointerMoved(40f, 30f, ANCHOR, CARD, 2_000_000_000L);
    controller.advance(4_100_000_000L);
    assertTrue(controller.isLocked(4_100_000_000L));
    controller.pointerMoved(600f, 500f, ANCHOR, CARD, 4_200_000_000L);
    assertTrue(controller.isOpen(6_000_000_000L));

    controller.dismiss();
    assertFalse(controller.isOpen(6_100_000_000L));
    controller.pointerMoved(40f, 30f, ANCHOR, CARD, 6_200_000_000L);
    assertFalse(controller.isOpen(7_000_000_000L));
    controller.pointerMoved(700f, 700f, ANCHOR, CARD, 7_100_000_000L);
    controller.pointerMoved(40f, 30f, ANCHOR, CARD, 7_200_000_000L);
    assertTrue(controller.isOpen(7_700_000_000L));
  }

  @Test
  void regressingClockDoesNotRewindVisibilityOrLockProgress() {
    UiHoverCardControllerV1 controller = new UiHoverCardControllerV1();
    controller.pointerMoved(40f, 30f, ANCHOR, CARD, 0L);
    assertTrue(controller.isOpen(1_000_000_000L));
    float before = controller.lockProgress(1_000_000_000L);
    assertEquals(0.5f, before, 0.001f);

    assertEquals(before, controller.lockProgress(400_000_000L), 0.001f);
    assertTrue(controller.isOpen(900_000_000L));
    assertTrue(controller.isLocked(2_000_000_000L));
  }

  @Test
  void perimeterProgressUsesThemeFocusColorAndGrowsClockwise() {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    UiFrameworkTestSupport.RecordingRenderContext half =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiPerimeterProgressV1.paint(
        half, UiRect.of(10f, 10f, 300f, 200f), 12f, 0.5f, colors.border(), colors.focus());
    UiFrameworkTestSupport.RecordingRenderContext full =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    UiPerimeterProgressV1.paint(
        full, UiRect.of(10f, 10f, 300f, 200f), 12f, 1f, colors.border(), colors.focus());

    assertTrue(half.lineSegments().size() > 0);
    assertTrue(full.lineSegments().size() > half.lineSegments().size());
    UiRenderContext.LineSegment first = full.lineSegments().get(0);
    assertEquals(22f, first.x1(), 0.001f);
    assertEquals(10f, first.y1(), 0.001f);
    assertTrue(first.x2() > first.x1());
    assertEquals(first.y1(), first.y2(), 0.001f);
    assertTrue(lineColorMatches(full, colors.focus()));
  }

  @Test
  void floatingWindowLayerDoesNotDismissOnOutsideClickOrBlockBaseInput() {
    UiLayerStackV1 stack = new UiLayerStackV1();
    UiRect viewport = UiRect.viewport(800f, 600f);
    stack.applyViewport(stack.prepareViewport(viewport));
    Space card = new Space(220, 140);
    stack.push(UiLayerKindV1.FLOATING_WINDOW, card, UiRect.of(300f, 120f, 220f, 140f), null);

    assertFalse(stack.outsideClick(40f, 40f).isPresent());
    assertEquals(1, stack.size());
    assertFalse(stack.blocksBase(40f, 40f));
    assertTrue(stack.blocksBase(360f, 160f));
    assertTrue(stack.hasModal() == false);
  }

  private static boolean lineColorMatches(
      UiFrameworkTestSupport.RecordingRenderContext context, int expected) {
    String expectedToken = ":" + Integer.toHexString(expected) + ":";
    return !context.lineSegments().isEmpty()
        && context.lineSegments().stream()
            .allMatch(
                segment ->
                    Math.abs(segment.x1() - segment.x2()) > 0.001f
                        || Math.abs(segment.y1() - segment.y2()) > 0.001f)
        && context.lines().stream().allMatch(line -> line.contains(expectedToken));
  }
}
