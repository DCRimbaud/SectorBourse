/*
 * 测试职责：验证公司名颜色解析的运行时色、玩家预设、默认值与透明回退契约。
 * 失败诊断：优先检查玩家势力是否仍被运行时色覆盖，或透明尺寸是否污染字体绘制。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CompanyNameColorV1Test {
  private static final int FALLBACK = 0xff102030;

  @Test
  void nonPlayerFactionUsesObservedRuntimeColor() {
    Map<String, Integer> colors = new HashMap<String, Integer>();
    colors.put("hegemony", Integer.valueOf(0xff45a1d2));

    int resolved =
        CompanyNameColorV1.resolve("hegemony", colors, PlayerFactionColorPresetV1.PURPLE, FALLBACK);
    assertNotEquals(0xff45a1d2, resolved);
    assertEquals(0xff, resolved >>> 24);
    assertReadableInActivePalette(resolved);
    assertTrue(((resolved >>> 16) & 0xff) < ((resolved >>> 8) & 0xff));
    assertTrue((resolved & 0xff) > ((resolved >>> 16) & 0xff));
  }

  @Test
  void playerFactionUsesPresetInsteadOfObservedColor() {
    Map<String, Integer> colors = Collections.singletonMap("player", Integer.valueOf(0xff123456));

    int resolved =
        CompanyNameColorV1.resolve("player", colors, PlayerFactionColorPresetV1.GREEN, FALLBACK);
    assertEquals(
        CompanyNameColorV1.correctForCurrentPalette(PlayerFactionColorPresetV1.GREEN.argb()),
        resolved);
    assertReadableInActivePalette(resolved);
  }

  @Test
  void defaultPresetIsPurple() {
    assertEquals(PlayerFactionColorPresetV1.PURPLE, PlayerFactionColorPresetV1.DEFAULT);
    assertEquals("purple", PlayerFactionColorPresetV1.DEFAULT.id());
  }

  @Test
  void unknownAndTransparentColorsFallBackAndPartialAlphaStaysVisible() {
    assertEquals(
        FALLBACK,
        CompanyNameColorV1.resolve(
            "unknown",
            Collections.<String, Integer>emptyMap(),
            PlayerFactionColorPresetV1.PURPLE,
            FALLBACK));
    assertEquals(
        FALLBACK, CompanyNameColorV1.normalizeRuntimeColor(Integer.valueOf(0x00112233), FALLBACK));
    assertEquals(
        0xff112233,
        CompanyNameColorV1.normalizeRuntimeColor(Integer.valueOf(0x55112233), FALLBACK));
  }

  @Test
  void paleRuntimeAndPresetColorsRemainDistinctAndReadable() {
    int[] paleColors = {0xffc8ffd2, 0xffffd28a, 0xff8fc7ff, 0xffe4d6ff, 0xffc7cbd1, 0xffffc266};
    for (int color : paleColors) {
      int corrected = CompanyNameColorV1.correctForLightSurface(color);
      assertReadableInActivePalette(corrected);
      assertTrue(
          luminance(corrected) <= 0.10d,
          "light-surface company names must stay much darker than white");
      assertTrue(TradingWorkstationPaletteV1.contrastRatio(corrected, 0xffffffff) >= 7.0d);
    }
  }

  @Test
  void darkPaletteLiftsDarkFactionColorsInsteadOfReusingLightModeCompression() {
    try {
      TradingWorkstationPaletteV1.activateMode(TerminalThemeModeV1.DARK);
      int resolved =
          CompanyNameColorV1.resolve(
              "hegemony",
              Collections.singletonMap("hegemony", 0xff1a2a44),
              PlayerFactionColorPresetV1.PURPLE,
              TradingWorkstationPaletteV1.TEXT);
      assertReadableInActivePalette(resolved);
      assertTrue(
          TradingWorkstationPaletteV1.relativeLuminance(resolved) > 0.35d,
          "dark surfaces must receive a brightened company color");
      for (PlayerFactionColorPresetV1 preset : PlayerFactionColorPresetV1.values()) {
        assertReadableInActivePalette(preset.displayArgb());
      }
    } finally {
      TradingWorkstationPaletteV1.activateMode(TerminalThemeModeV1.LIGHT);
    }
  }

  private static void assertReadableInActivePalette(int argb) {
    for (int surface : CompanyNameColorV1.activePaletteSurfaces()) {
      assertTrue(
          TradingWorkstationPaletteV1.contrastRatio(argb, surface) >= 7.0d,
          "company name must reach 7:1 on every active surface");
    }
  }

  private static double luminance(int argb) {
    return 0.2126d * linear((argb >>> 16) & 0xff)
        + 0.7152d * linear((argb >>> 8) & 0xff)
        + 0.0722d * linear(argb & 0xff);
  }

  private static double linear(int channel) {
    double value = channel / 255d;
    return value <= 0.04045d ? value / 12.92d : Math.pow((value + 0.055d) / 1.055d, 2.4d);
  }
}
