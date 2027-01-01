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
  void chamferedPanelRingClosesAroundRoundedOpeningWithoutChangingContours() {
    float outerX = 0f;
    float outerY = 0f;
    float outerWidth = 520f;
    float outerHeight = 320f;
    float holeX = 90f;
    float holeY = 72f;
    float holeWidth = 340f;
    float holeHeight = 176f;
    float holeRadius = 28f;
    float[] vertices = new float[TradingWorkstationPortholeV1.RING_VERTEX_FLOATS];

    int written =
        TradingWorkstationPortholeV1.writeChamferedRingVertices(
            outerX,
            outerY,
            outerWidth,
            outerHeight,
            22f,
            8f,
            22f,
            8f,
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
  void breathingPhaseStaysBoundedAndIsDeterministic() {
    long period = TradingWorkstationPortholeV1.BREATH_PERIOD_NANOS;
    long high = period / 4L;
    long low = period * 3L / 4L;
    assertEquals(0.5f, TradingWorkstationPortholeV1.breathingPhase(0L), 0.0001f);
    assertEquals(1f, TradingWorkstationPortholeV1.breathingPhase(high), 0.0001f);
    assertEquals(0f, TradingWorkstationPortholeV1.breathingPhase(low), 0.0001f);
    assertEquals(0.5f, TradingWorkstationPortholeV1.breathingPhase(period), 0.0001f);
    assertEquals(0.5f, TradingWorkstationPortholeV1.breathingPhase(-period), 0.0001f);
    assertTrue(TradingWorkstationPortholeV1.breathingPhase(period / 2L) >= 0.49f);
    assertTrue(TradingWorkstationPortholeV1.breathingPhase(period / 2L) <= 0.51f);
  }

  @Test
  void sparseContentFillsRemainingSafeAreaWithoutArtificialCaps() {
    TradingWorkstationLayoutV1.Bounds porthole =
        TradingWorkstationPortholeV1.remainingBelow(0f, 0f, 800f, 600f, 200f);
    assertNotNull(porthole);
    float availableWidth = 800f - TradingWorkstationPortholeV1.SIDE_MARGIN * 2f;
    float expectedTop = 200f + TradingWorkstationPortholeV1.CONTENT_GAP;
    float expectedBottom = 600f - TradingWorkstationPortholeV1.BOTTOM_MARGIN;
    // 稀疏内容后的安全区域必须完整成为舷窗，不能再次被固定 720x190 上限截短并在底部留下空白。
    assertEquals(availableWidth, porthole.width(), 0.001f);
    assertEquals(TradingWorkstationPortholeV1.SIDE_MARGIN, porthole.x(), 0.001f);
    assertEquals(expectedTop, porthole.y(), 0.001f);
    assertEquals(expectedBottom - expectedTop, porthole.height(), 0.001f);
    assertEquals(expectedBottom, porthole.bottom(), 0.001f);
  }

  @Test
  void squareHeatmapLeavesRightSideForTheSingleObservationWindow() {
    // 行业热力图占据 600×600 正方形后，右侧全部安全区域应成为唯一舷窗；
    // 左边只隔共享内容缝，右边与底部沿用宿主安全边距，不能人为截短成一枚小窗。
    TradingWorkstationLayoutV1.Bounds porthole =
        TradingWorkstationPortholeV1.remainingBeside(0f, 0f, 1000f, 600f, 600f);
    assertNotNull(porthole);
    float expectedWidth =
        1000f
            - 600f
            - TradingWorkstationPortholeV1.CONTENT_GAP
            - TradingWorkstationPortholeV1.SIDE_MARGIN;
    float expectedHeight =
        600f
            - TradingWorkstationPortholeV1.CONTENT_GAP
            - TradingWorkstationPortholeV1.BOTTOM_MARGIN;
    assertEquals(600f + TradingWorkstationPortholeV1.CONTENT_GAP, porthole.x(), 0.001f);
    assertEquals(TradingWorkstationPortholeV1.CONTENT_GAP, porthole.y(), 0.001f);
    assertEquals(expectedWidth, porthole.width(), 0.001f);
    assertEquals(expectedHeight, porthole.height(), 0.001f);
    assertEquals(1000f - TradingWorkstationPortholeV1.SIDE_MARGIN, porthole.right(), 0.001f);
    assertEquals(600f - TradingWorkstationPortholeV1.BOTTOM_MARGIN, porthole.bottom(), 0.001f);

    assertNull(TradingWorkstationPortholeV1.remainingBeside(0f, 0f, 620f, 600f, 600f));
    assertNull(TradingWorkstationPortholeV1.remainingBeside(0f, 0f, 1000f, 0f, 600f));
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
    // 内容底 = 20 + (100 - 2*5) = 110；舷窗顶 = 122；底部安全边 = 20 + 360 - 36 = 344，因此高度应为 222。
    assertEquals(122f, sparse.y(), 0.001f);
    assertEquals(222f, sparse.height(), 0.001f);
    assertEquals(464f, sparse.width(), 0.001f);
    assertEquals(28f, sparse.x(), 0.001f);
    assertEquals(344f, sparse.bottom(), 0.001f);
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
    assertThrows(
        IllegalArgumentException.class,
        () -> TradingWorkstationPortholeV1.remainingBeside(Float.NaN, 0f, 1000f, 600f, 600f));
    assertNull(TradingWorkstationPortholeV1.remainingBelow(0f, 0f, 0f, 600f, 200f));
  }
}
