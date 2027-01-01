/*
 * 测试职责：验证共享工作台切角装甲几何和 hover 强调段留在面板安全边带内。
 * 失败不变量：旧 ASCII 槽或常驻装饰段不得重新暴露；hover 段不得侵入正文安全区。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import org.junit.jupiter.api.Test;

class TradingWorkstationChromeV1Test {
  @Test
  void sharedArmorPolygonWritesEightOrderedVertices() {
    float[] output = new float[TradingWorkstationChromeV1.ARMOR_POLYGON_FLOAT_COUNT];

    assertTrue(
        TradingWorkstationChromeV1.writeArmorPolygon(output, 10f, 20f, 100f, 60f, 8f, 2f, 8f, 2f));

    assertArrayEquals(
        new float[] {
          18f, 20f, 108f, 20f, 110f, 22f, 110f, 72f,
          102f, 80f, 12f, 80f, 10f, 78f, 10f, 28f
        },
        output,
        0.0001f);
  }

  @Test
  void sharedArmorPolygonClampsTinyShapesAndRejectsInvalidInput() {
    float[] output = new float[TradingWorkstationChromeV1.ARMOR_POLYGON_FLOAT_COUNT];
    assertTrue(
        TradingWorkstationChromeV1.writeArmorPolygon(output, 0f, 0f, 10f, 8f, 99f, 99f, 99f, 99f));
    assertArrayEquals(
        new float[] {
          3.6f, 0f, 6.4f, 0f, 10f, 3.6f, 10f, 4.4f,
          6.4f, 8f, 3.6f, 8f, 0f, 4.4f, 0f, 3.6f
        },
        output,
        0.0001f);

    assertFalse(
        TradingWorkstationChromeV1.writeArmorPolygon(
            new float[15], 0f, 0f, 10f, 8f, 1f, 1f, 1f, 1f));
    assertFalse(
        TradingWorkstationChromeV1.writeArmorPolygon(output, 0f, 0f, 0f, 8f, 1f, 1f, 1f, 1f));
    assertFalse(
        TradingWorkstationChromeV1.writeArmorPolygon(
            output, Float.NaN, 0f, 10f, 8f, 1f, 1f, 1f, 1f));
  }

  @Test
  void insetArmorCutKeepsSmallLayersOnTheSameDiagonal() {
    assertEquals(0f, TradingWorkstationChromeV1.insetArmorRingCut(0f, 2f, 2f), 0.0001f);
    assertEquals(
        0.5f,
        TradingWorkstationChromeV1.insetArmorRingCut(1.1f, 2f, 2f),
        0.0001f,
        "非零小切角内缩后不能退化成直角，否则面层与蓝色斜面不再贴合");
    assertTrue(
        TradingWorkstationChromeV1.insetArmorRingCut(2.4f, 1.2f, 1.2f) > 0.5f,
        "仍有充足余量时必须继续按原平行公式收窄，而不是固定成最小常量");
  }

  @Test
  void sharedArmorBevelWritesSevenOrderedSegments() {
    float[] output = new float[TradingWorkstationChromeV1.ARMOR_BEVEL_FLOAT_COUNT];

    int count = TradingWorkstationChromeV1.writeArmorBevel(output, 10f, 20f, 100f, 40f, 8f, 2f);

    assertEquals(7, count);
    assertArrayEquals(
        new float[] {19.1f, 21.1f, 106.9f, 21.1f, 0.13f, 4.5f, 0f},
        slice(output, 0, TradingWorkstationChromeV1.ARMOR_BEVEL_STRIDE),
        0.0001f);
    int last = 6 * TradingWorkstationChromeV1.ARMOR_BEVEL_STRIDE;
    assertArrayEquals(
        new float[] {15.2f, 56.8f, 98.8f, 56.8f, 0.86f, 1.0f, 4f},
        slice(output, last, TradingWorkstationChromeV1.ARMOR_BEVEL_STRIDE),
        0.0001f);
    for (int segment = 0; segment < count; segment++) {
      int layerOffset =
          segment * TradingWorkstationChromeV1.ARMOR_BEVEL_STRIDE
              + TradingWorkstationChromeV1.ARMOR_BEVEL_LAYER;
      int layer = Math.round(output[layerOffset]);
      assertTrue(
          layer >= 0 && layer < TradingWorkstationChromeV1.ArmorBevelLayerV1.values().length);
    }
    assertEquals(
        0,
        TradingWorkstationChromeV1.writeArmorBevel(
            new float[TradingWorkstationChromeV1.ARMOR_BEVEL_FLOAT_COUNT - 1],
            10f,
            20f,
            100f,
            40f,
            8f,
            2f));
    assertEquals(0, TradingWorkstationChromeV1.writeArmorBevel(output, 10f, 20f, 0f, 40f, 8f, 2f));
  }

  @Test
  void runtimeAndPreviewShareArmorGeometryWriters() throws Exception {
    String runtime =
        new String(
            Files.readAllBytes(
                Paths.get(
                    "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                        + "TradingTerminalWorkstationPaintV1.java")),
            StandardCharsets.UTF_8);
    String preview =
        new String(
            Files.readAllBytes(
                Paths.get(
                    "tools/ui_preview/org/sectorbourse/preview/"
                        + "PreviewWorkstationChromeAdapterV1.java")),
            StandardCharsets.UTF_8);

    assertTrue(runtime.contains("TradingWorkstationChromeV1.writeArmorPolygon("));
    assertTrue(runtime.contains("TradingWorkstationChromeV1.writeArmorBevel("));
    assertTrue(runtime.contains("TradingWorkstationChromeV1.HEADER_ARMOR_SHADOW_ALPHA"));
    assertTrue(runtime.contains("TradingWorkstationChromeV1.HEADER_ARMOR_OUTER_EDGE_ALPHA"));
    assertTrue(runtime.contains("TradingWorkstationChromeV1.HEADER_ARMOR_FACE_EDGE_ALPHA"));
    assertTrue(runtime.contains("TradingWorkstationChromeV1.PANEL_ARMOR_CHANNEL_ALPHA"));
    assertTrue(preview.contains("TradingWorkstationChromeV1.writeArmorPolygon("));
    assertTrue(preview.contains("TradingWorkstationChromeV1.writeArmorBevel("));
    assertTrue(preview.contains("TradingWorkstationChromeV1.HEADER_ARMOR_SHADOW_ALPHA"));
    assertTrue(preview.contains("TradingWorkstationChromeV1.HEADER_ARMOR_OUTER_EDGE_ALPHA"));
    assertTrue(preview.contains("TradingWorkstationChromeV1.HEADER_ARMOR_FACE_EDGE_ALPHA"));
    assertTrue(preview.contains("TradingWorkstationChromeV1.PANEL_ARMOR_CHANNEL_ALPHA"));
    assertFalse(preview.contains("spacecraftPanelShape("));
    assertFalse(preview.contains("drawLightLine("));
    assertFalse(preview.contains("mix(border, ACCENT"));
  }

  @Test
  void hoverAccentsUseSharedArmorSegmentsInsideTheChromeBand() {
    TradingWorkstationLayoutV1 layout = TradingWorkstationLayoutV1.resolve(1920f, 1080f);
    List<TradingWorkstationChromeV1.SegmentV1> accents =
        TradingWorkstationChromeV1.hoverAccentSegments(layout.chart());

    assertTrue(accents.size() >= 16);
    for (TradingWorkstationChromeV1.SegmentV1 segment : accents) {
      assertTrue(
          TradingWorkstationChromeV1.isShellOnly(layout, segment),
          "hover accent left the safe chrome band: "
              + segment.x1()
              + ","
              + segment.y1()
              + " -> "
              + segment.x2()
              + ","
              + segment.y2());
    }
  }

  @Test
  void hoverAccentsStayInsideSafeBandsAcrossViewports() {
    int[][] viewports = {
      {1366, 768},
      {1920, 1080},
      {2560, 1440}
    };
    for (int[] viewport : viewports) {
      TradingWorkstationLayoutV1 layout =
          TradingWorkstationLayoutV1.resolve(viewport[0], viewport[1]);
      List<TradingWorkstationChromeV1.SegmentV1> accents =
          TradingWorkstationChromeV1.hoverAccentSegments(layout.chart());
      assertFalse(accents.isEmpty());
      for (TradingWorkstationChromeV1.SegmentV1 segment : accents) {
        assertTrue(
            TradingWorkstationChromeV1.isShellOnly(layout, segment),
            () -> "hover accent crossed content at " + viewport[0] + "x" + viewport[1]);
      }
    }
  }

  @Test
  void decorationBandLeavesAStrictContentInset() {
    assertTrue(
        TradingWorkstationChromeV1.PANEL_CHROME_BAND
            < TradingWorkstationChromeV1.MIN_CONTENT_INSET);
    assertTrue(
        TradingWorkstationChromeV1.PANEL_INNER_RAIL_INSET
            < TradingWorkstationChromeV1.MIN_CONTENT_INSET);
  }

  @Test
  void panelChromeDoesNotProjectContentCrossingBeams() throws Exception {
    String runtime =
        new String(
            Files.readAllBytes(
                Paths.get(
                    "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                        + "TradingTerminalWorkstationPaintV1.java")),
            StandardCharsets.UTF_8);
    String preview =
        new String(
            Files.readAllBytes(
                Paths.get(
                    "tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java")),
            StandardCharsets.UTF_8);
    String chrome =
        new String(
            Files.readAllBytes(
                Paths.get("src/main/java/org/sectorbourse/ui/TradingWorkstationChromeV1.java")),
            StandardCharsets.UTF_8);
    // 面板级斜向光束会穿过卡片和弹窗，已被玩家多次在实机中识别为撕裂；共享层不得重新生成。
    assertFalse(runtime.contains("drawPanelLightBeams"));
    assertFalse(runtime.contains("panelLightScratch"));
    assertFalse(preview.contains("drawPanelLightBeams"));
    assertFalse(chrome.contains("writePanelLightBeams"));
  }

  @Test
  void legacyAsciiAndAlwaysOnDecorativeChromeAreGone() throws Exception {
    String source =
        new String(
            Files.readAllBytes(
                Paths.get("src/main/java/org/sectorbourse/ui/TradingWorkstationChromeV1.java")),
            StandardCharsets.UTF_8);
    assertFalse(source.contains("asciiMicroNodes"));
    assertFalse(source.contains("decorativeSegments"));
    assertFalse(source.contains("AsciiGlitchPatternV1"));
  }

  private static float[] slice(float[] source, int offset, int length) {
    float[] result = new float[length];
    System.arraycopy(source, offset, result, 0, length);
    return result;
  }
}
