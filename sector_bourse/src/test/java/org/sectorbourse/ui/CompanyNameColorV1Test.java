/*
 * 测试职责：验证公司名颜色解析的运行时色、玩家预设、默认值与透明回退契约。
 * 失败诊断：优先检查玩家势力是否仍被运行时色覆盖，或透明尺寸是否污染字体绘制。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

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

    assertEquals(
        0xff45a1d2,
        CompanyNameColorV1.resolve(
            "hegemony", colors, PlayerFactionColorPresetV1.PURPLE, FALLBACK));
  }

  @Test
  void playerFactionUsesPresetInsteadOfObservedColor() {
    Map<String, Integer> colors = Collections.singletonMap("player", Integer.valueOf(0xff123456));

    assertEquals(
        PlayerFactionColorPresetV1.GREEN.argb(),
        CompanyNameColorV1.resolve("player", colors, PlayerFactionColorPresetV1.GREEN, FALLBACK));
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
}
