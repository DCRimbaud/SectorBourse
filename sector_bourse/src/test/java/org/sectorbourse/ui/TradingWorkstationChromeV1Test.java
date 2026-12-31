/*
 * 测试职责：验证共享工作台圆角几何和 hover 强调段留在面板安全边带内。
 * 失败不变量：旧 ASCII 槽或常驻装饰段不得重新暴露；hover 段不得侵入正文安全区。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import org.junit.jupiter.api.Test;

class TradingWorkstationChromeV1Test {
  @Test
  void hoverAccentsUseSharedRoundedSegmentsInsideTheChromeBand() {
    TradingWorkstationLayoutV1 layout = TradingWorkstationLayoutV1.resolve(1920f, 1080f);
    List<TradingWorkstationChromeV1.SegmentV1> accents =
        TradingWorkstationChromeV1.hoverAccentSegments(layout.chart());

    assertTrue(accents.size() >= 18);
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
}
