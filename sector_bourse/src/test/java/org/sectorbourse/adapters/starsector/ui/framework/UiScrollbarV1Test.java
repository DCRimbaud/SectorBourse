/*
 * 测试职责：保护共享滚动条对宿主滚轮单位的归一化与单次档位上限。
 * 失败诊断：优先检查 ±1/±120 是否映射到同一行数，再检查异常值、零值和超大滚轮不会越界。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class UiScrollbarV1Test {
  @Test
  void wheelRowsNormalizesHostNotchesAndCapsBurstMagnitude() {
    assertEquals(-2, UiScrollbarV1.wheelRows(1f, 2));
    assertEquals(2, UiScrollbarV1.wheelRows(-1f, 2));
    assertEquals(-2, UiScrollbarV1.wheelRows(120f, 2));
    assertEquals(2, UiScrollbarV1.wheelRows(-120f, 2));
    assertEquals(-4, UiScrollbarV1.wheelRows(240f, 2));
    assertEquals(16, UiScrollbarV1.wheelRows(-10000f, 2));
    assertEquals(0, UiScrollbarV1.wheelRows(0f, 2));
    assertEquals(0, UiScrollbarV1.wheelRows(Float.NaN, 2));
    assertEquals(0, UiScrollbarV1.wheelRows(1f, 0));
  }

  @Test
  void pointerReleaseAndCancellationUpdateHoverFromFinalState() {
    UiScrollbarV1 scrollbar = new UiScrollbarV1();
    UiRect hit = UiRect.hostBounds(90f, 0f, 10f, 100f);
    UiRect track = UiRect.hostBounds(94f, 1f, 5f, 98f);
    float[] requested = new float[] {0f};
    UiScrollbarV1.FractionConsumer onScroll = value -> requested[0] = value;

    assertTrue(scrollbar.handlePointerDown(hit, track, 0.5f, 0f, 95f, 20f, onScroll));
    assertTrue(scrollbar.hovered());
    assertTrue(scrollbar.handlePointerMove(hit, track, 0.5f, 0f, 95f, 200f, onScroll));
    assertEquals(1f, requested[0], 0.0001f);
    assertTrue(scrollbar.handlePointerUp(hit, 95f, 140f));
    assertFalse(scrollbar.dragging());
    assertFalse(scrollbar.hovered(), "release outside the track must clear dragged hover");

    assertTrue(scrollbar.handlePointerDown(hit, track, 0.5f, 0f, 95f, 20f, onScroll));
    assertTrue(scrollbar.handlePointerUp(hit, 95f, 20f));
    assertFalse(scrollbar.dragging());
    assertTrue(scrollbar.hovered(), "release on the track keeps hover until pointer leaves");

    assertTrue(scrollbar.handlePointerDown(hit, track, 0.5f, 0f, 95f, 20f, onScroll));
    scrollbar.cancelDrag();
    assertFalse(scrollbar.dragging());
    assertFalse(scrollbar.hovered(), "lost pointer capture must not leave hover stuck");
  }
}
