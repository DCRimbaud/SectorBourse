/*
 * 测试职责：锁定 default12/default13 等逻辑字号别名都映射到游戏默认 BMFont，而非不存在的同名文件。
 * 边界：只调用纯函数，不读取游戏全局、纹理或活动战役。
 */
package org.sectorbourse.adapters.starsector.ui.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class StarsectorBitmapFontV1Test {
  private static final String GAME_DEFAULT = "graphics/fonts/insignia15LTaa.fnt";

  @Test
  void logicalDefaultSizesShareTheGameDefaultFontFile() {
    for (String alias : new String[] {"default", "default11", "default12", "default13bold"}) {
      assertTrue(StarsectorBitmapFontV1.isLogicalDefaultAlias(alias), alias);
      assertEquals(
          GAME_DEFAULT,
          StarsectorBitmapFontV1.normalizeFontKey(alias, GAME_DEFAULT),
          "logical default alias must not probe a non-existent FNT: " + alias);
    }
  }

  @Test
  void explicitAndUnknownFontKeysRemainUnchanged() {
    assertEquals(
        "insignia15LTaa", StarsectorBitmapFontV1.normalizeFontKey("insignia15LTaa", GAME_DEFAULT));
    assertEquals("defaulting", StarsectorBitmapFontV1.normalizeFontKey("defaulting", GAME_DEFAULT));
    assertEquals(
        "graphics/fonts/insignia15LTaa.fnt",
        StarsectorBitmapFontV1.normalizeFontKey("default12", ""));
  }
}
