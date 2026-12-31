/*
 * 测试职责：验证飞船舷窗几何只由真实内容测量后的剩余空间决定，并在空间不足时隐藏。
 * 边界：只做纯几何与阈值测试，不启动游戏、不读取资源或正式存档。
 * 最近修改：2026-12-27。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TradingWorkstationPortholeV1Test {
  @Test
  void glassReflectionBandsStayInsideTheOpeningAndClampTheirOpacity() {
    float[] target = new float[TradingWorkstationPortholeV1.GLASS_REFLECTION_FLOAT_COUNT];
    float x = 20f;
    float y = 30f;
    float width = 720f;
    float height = 420f;
    int count =
        TradingWorkstationPortholeV1.writeGlassReflectionBands(
            x, y, width, height, TradingWorkstationPortholeV1.GLASS_FLOW_PERIOD_NANOS / 4L, target);
    assertEquals(TradingWorkstationPortholeV1.MAX_GLASS_REFLECTION_BANDS, count);
    for (int index = 0; index < count; index++) {
      int offset = index * TradingWorkstationPortholeV1.GLASS_REFLECTION_STRIDE;
      float halfWidth = target[offset + 4] * 0.5f;
      float alpha = target[offset + 5];
      assertTrue(alpha > 0f && alpha <= TradingWorkstationPortholeV1.GLASS_REFLECTION_MAX_ALPHA);
      assertTrue(target[offset] - halfWidth >= x);
      assertTrue(target[offset + 2] + halfWidth <= x + width);
      assertTrue(target[offset + 1] - halfWidth >= y);
      assertTrue(target[offset + 3] + halfWidth <= y + height);
    }
    assertEquals(0, TradingWorkstationPortholeV1.writeGlassReflectionBands(x, y, 60f, 40f, target));
  }

  @Test
  void openingUsesLargeSpaceshipWindowCornerRadius() {
    assertEquals(64f, TradingWorkstationPortholeV1.OPENING_RADIUS, 0.001f);
    assertEquals(6f, TradingWorkstationPortholeV1.FRAME_BAND, 0.001f);
    // 小舷窗不再被 64px 上限拉成圆头胶囊，而是保留更长的直线窗段。
    assertEquals(26.4f, TradingWorkstationPortholeV1.openingRadius(356f, 110f), 0.001f);
    assertTrue(TradingWorkstationPortholeV1.openingRadius(356f, 110f) < 64f * 0.5f);
    // 大舷窗仍达到原版足够大的 64px 圆弧上限，不能因为小窗调整而缩小。
    assertEquals(64f, TradingWorkstationPortholeV1.openingRadius(300f, 400f), 0.001f);
    assertEquals(0f, TradingWorkstationPortholeV1.openingRadius(0f, 100f), 0.001f);
  }

  @Test
  void portholeRingMeshClosesAndKeepsEveryVertexOnItsOwnContour() {
    float outerX = 0f;
    float outerY = 0f;
    float outerWidth = 368f;
    float outerHeight = 930f;
    float holeX = 22f;
    float holeY = 500f;
    float holeWidth = 324f;
    float holeHeight = 110f;
    float holeRadius = TradingWorkstationPortholeV1.openingRadius(holeWidth, holeHeight);
    float[] vertices = new float[TradingWorkstationPortholeV1.RING_VERTEX_FLOATS];

    int written =
        TradingWorkstationPortholeV1.writeRingVertices(
            outerX,
            outerY,
            outerWidth,
            outerHeight,
            16f,
            holeX,
            holeY,
            holeWidth,
            holeHeight,
            holeRadius,
            vertices);

    assertEquals(TradingWorkstationPortholeV1.RING_VERTEX_FLOATS, written);
    for (int index = 0; index < written; index += 4) {
      float outerPointX = vertices[index];
      float outerPointY = vertices[index + 1];
      float innerPointX = vertices[index + 2];
      float innerPointY = vertices[index + 3];
      assertTrue(outerPointX >= outerX && outerPointX <= outerX + outerWidth);
      assertTrue(outerPointY >= outerY && outerPointY <= outerY + outerHeight);
      assertTrue(innerPointX >= holeX && innerPointX <= holeX + holeWidth);
      assertTrue(innerPointY >= holeY && innerPointY <= holeY + holeHeight);
    }
    int last = written - 4;
    assertEquals(vertices[0], vertices[last], 0.001f);
    assertEquals(vertices[1], vertices[last + 1], 0.001f);
    assertEquals(vertices[2], vertices[last + 2], 0.001f);
    assertEquals(vertices[3], vertices[last + 3], 0.001f);
  }

  @Test
  void breathingGlassStaysSubtleWhiteWithBlueGreenTint() {
    long period = TradingWorkstationPortholeV1.BREATH_PERIOD_NANOS;
    long high = period / 4L;
    long low = period * 3L / 4L;
    assertEquals(0.5f, TradingWorkstationPortholeV1.breathingPhase(0L), 0.0001f);
    assertEquals(1f, TradingWorkstationPortholeV1.breathingPhase(high), 0.0001f);
    assertEquals(0f, TradingWorkstationPortholeV1.breathingPhase(low), 0.0001f);
    assertEquals(0.5f, TradingWorkstationPortholeV1.breathingPhase(period), 0.0001f);
    assertEquals(0.5f, TradingWorkstationPortholeV1.breathingPhase(-period), 0.0001f);

    assertEquals(0.05f, TradingWorkstationPortholeV1.glassWhiteAlpha(low), 0.0001f);
    assertEquals(0.10f, TradingWorkstationPortholeV1.glassWhiteAlpha(high), 0.0001f);
    assertEquals(0f, TradingWorkstationPortholeV1.glassSheenAlpha(low), 0.0001f);
    assertEquals(0.05f, TradingWorkstationPortholeV1.glassSheenAlpha(high), 0.0001f);
    assertTrue(
        TradingWorkstationPortholeV1.glassWhiteAlpha(high)
                + TradingWorkstationPortholeV1.glassSheenAlpha(high)
            <= 0.15f + 0.0001f);
    assertEquals(0.015f, TradingWorkstationPortholeV1.glassTintAlpha(low), 0.0001f);
    assertEquals(0.045f, TradingWorkstationPortholeV1.glassTintAlpha(high), 0.0001f);
    assertEquals(0.10f, TradingWorkstationPortholeV1.glassRimAlpha(low), 0.0001f);
    assertEquals(0.32f, TradingWorkstationPortholeV1.glassRimAlpha(high), 0.0001f);
    assertEquals(0x62bfca, TradingWorkstationPortholeV1.GLASS_TINT_RGB);
  }

  @Test
  void sparseContentLeavesRemainingPortholeWithSafeMargins() {
    TradingWorkstationLayoutV1.Bounds porthole =
        TradingWorkstationPortholeV1.remainingBelow(0f, 0f, 800f, 600f, 200f);
    assertNotNull(porthole);
    float availableWidth = 800f - TradingWorkstationPortholeV1.SIDE_MARGIN * 2f;
    assertEquals(TradingWorkstationPortholeV1.MAX_INLINE_WIDTH, porthole.width(), 0.001f);
    assertEquals(
        TradingWorkstationPortholeV1.SIDE_MARGIN
            + (availableWidth - TradingWorkstationPortholeV1.MAX_INLINE_WIDTH),
        porthole.x(),
        0.001f);
    assertEquals(200f + TradingWorkstationPortholeV1.CONTENT_GAP, porthole.y(), 0.001f);
    assertEquals(TradingWorkstationPortholeV1.MAX_INLINE_HEIGHT, porthole.height(), 0.001f);
  }

  @Test
  void denseContentHidesPortholeBelowMinimumVisibleHeight() {
    float bottom = 600f - TradingWorkstationPortholeV1.BOTTOM_MARGIN;
    float exactTop = bottom - TradingWorkstationPortholeV1.MIN_VISIBLE_HEIGHT;
    float contentBottom = exactTop - TradingWorkstationPortholeV1.CONTENT_GAP;
    assertNotNull(TradingWorkstationPortholeV1.remainingBelow(0f, 0f, 800f, 600f, contentBottom));
    assertNull(
        TradingWorkstationPortholeV1.remainingBelow(0f, 0f, 800f, 600f, contentBottom + 0.1f));
    assertNull(TradingWorkstationPortholeV1.remainingBelow(0f, 0f, 800f, 600f, 560f));
    assertNull(TradingWorkstationPortholeV1.remainingBelow(0f, 0f, 120f, 600f, 100f));
  }

  @Test
  void scrollViewportMeasurementAccountsForPaddingAndFitsBothModes() {
    TradingWorkstationLayoutV1.Bounds sparse =
        TradingWorkstationPortholeV1.remainingInViewport(10f, 20f, 500f, 360f, 100f, 5f);
    assertNotNull(sparse);
    // 内容底 = 20 + (100 - 2*5) = 110；舷窗顶 = 122；高度受共享上限约束为 190。
    assertEquals(122f, sparse.y(), 0.001f);
    assertEquals(TradingWorkstationPortholeV1.MAX_INLINE_HEIGHT, sparse.height(), 0.001f);
    assertEquals(312f, sparse.bottom(), 0.001f);
    TradingWorkstationLayoutV1.Bounds dense =
        TradingWorkstationPortholeV1.remainingInViewport(10f, 20f, 500f, 360f, 340f, 5f);
    // 内容底 = 20 + 330 = 350，剩余高度为负 → 隐藏。
    assertNull(dense);
    assertNull(TradingWorkstationPortholeV1.remainingInViewport(10f, 20f, 500f, 360f, 0f, 5f));
  }

  @Test
  void invalidGeometryFailsClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () -> TradingWorkstationPortholeV1.remainingBelow(Float.NaN, 0f, 800f, 600f, 200f));
    assertThrows(
        IllegalArgumentException.class,
        () -> TradingWorkstationPortholeV1.remainingInViewport(0f, 0f, 800f, 600f, -1f, 5f));
    assertNull(TradingWorkstationPortholeV1.remainingBelow(0f, 0f, 0f, 600f, 200f));
  }
}
