/*
 * 测试职责：验证入场交叉过渡的单标量边界、缓动、跳过和 retained 标题节点绘制。
 * 失败诊断：先检查 520ms/三方缓动常量，再检查 alpha 互补、完成幂等与纹理回退路径。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EntryTitleCrossfadeV1Test {
  @Test
  void singleScalarDrivesSymmetricCubicCrossfade() {
    EntryTitleCrossfadeV1 motion = new EntryTitleCrossfadeV1(false);

    assertTrue(EntryTitleCrossfadeV1.DURATION_SECONDS >= 0.45f);
    assertTrue(EntryTitleCrossfadeV1.DURATION_SECONDS <= 0.60f);
    assertEquals(0f, motion.progress(), 0.0001f);
    assertEquals(1f, motion.titleAlpha(), 0.0001f);
    assertEquals(0f, motion.mainAlpha(), 0.0001f);
    assertTrue(motion.isActive());

    assertTrue(motion.advance(0.13f));
    assertEquals(0.0625f, motion.progress(), 0.0001f);
    assertEquals(motion.titleAlpha() + motion.mainAlpha(), 1f, 0.0001f);

    assertTrue(motion.advance(0.13f));
    assertEquals(0.5f, motion.progress(), 0.0001f);
    assertEquals(0.5f, motion.titleAlpha(), 0.0001f);
    assertEquals(0.5f, motion.mainAlpha(), 0.0001f);

    assertTrue(motion.advance(0.13f));
    assertEquals(0.9375f, motion.progress(), 0.0001f);
    assertTrue(motion.advance(1f));
    assertEquals(1f, motion.progress(), 0.0001f);
    assertEquals(0f, motion.titleAlpha(), 0.0001f);
    assertEquals(1f, motion.mainAlpha(), 0.0001f);
    assertFalse(motion.isActive());
  }

  @Test
  void skipCompletesImmediatelyAndReducedMotionStartsCompleted() {
    EntryTitleCrossfadeV1 motion = new EntryTitleCrossfadeV1(false);
    assertTrue(motion.complete());
    assertFalse(motion.isActive());
    assertEquals(1f, motion.mainAlpha(), 0.0001f);
    assertFalse(motion.complete());
    assertFalse(motion.advance(1f));

    EntryTitleCrossfadeV1 reduced = new EntryTitleCrossfadeV1(true);
    assertFalse(reduced.isActive());
    assertEquals(1f, reduced.mainAlpha(), 0.0001f);
    assertEquals(0f, reduced.titleAlpha(), 0.0001f);
    assertFalse(reduced.complete());
  }

  @Test
  void invalidFrameDeltaIsRejected() {
    EntryTitleCrossfadeV1 motion = new EntryTitleCrossfadeV1(false);
    assertThrows(IllegalArgumentException.class, () -> motion.advance(-0.01f));
    assertThrows(IllegalArgumentException.class, () -> motion.advance(Float.NaN));
  }

  @Test
  void retainedOverlayUsesSharedProgressWithoutRelayout() {
    EntryTitleCrossfadeV1 motion = new EntryTitleCrossfadeV1(false);
    UiRoot root = new UiRoot(new EntryTitleOverlayV1(motion));
    root.layout(UiRect.viewport(1920f, 1080f));
    UiRect initialBounds = root.content().bounds();
    UiFrameworkTestSupport.RecordingRenderContext first =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());

    root.paint(first);

    assertTrue(
        first.sprites().stream()
            .anyMatch(sprite -> sprite.contains(EntryTitleOverlayV1.WORDMARK_RESOURCE)));
    assertTrue(first.texts().stream().anyMatch(text -> text.contains("STOCK EXCHANGE TERMINAL")));
    assertEquals(initialBounds, root.content().bounds());

    motion.advance(0.26f);
    UiFrameworkTestSupport.RecordingRenderContext middle =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(middle);
    assertEquals(initialBounds, root.content().bounds());
    assertTrue(
        middle.sprites().stream()
            .anyMatch(sprite -> sprite.contains(":0.5:") || sprite.contains("0.5")));
    assertTrue(
        middle.texts().stream()
            .anyMatch(text -> text.contains("0.440000") || text.contains("0.44")));

    motion.complete();
    UiFrameworkTestSupport.RecordingRenderContext completed =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.paint(completed);
    assertTrue(completed.sprites().isEmpty());
    assertTrue(completed.fills().isEmpty());
    assertTrue(completed.strokes().isEmpty());
    assertTrue(completed.texts().isEmpty());
  }
}
