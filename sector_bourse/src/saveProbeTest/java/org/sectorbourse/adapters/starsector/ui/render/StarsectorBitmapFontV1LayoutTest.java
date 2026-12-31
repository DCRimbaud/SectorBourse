/*
 * 测试职责：验证 BMFont 行盒、默认字体解析、图集 UV 翻转和 primitive 字形表回退。
 * 边界：只测试纯几何与内存字形表，不加载游戏全局对象、字体纹理或正式存档。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.ui.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;

class StarsectorBitmapFontV1LayoutTest {
  @Test
  void centersTheFontLineBoxInsideTallerAndShorterDrawBounds() {
    assertEquals(7.5f, StarsectorBitmapFontV1.lineTop(UiRect.hostBounds(2f, 4f, 100f, 24f), 17));
    assertEquals(4f, StarsectorBitmapFontV1.lineTop(UiRect.hostBounds(2f, 4f, 100f, 17f), 17));
    assertEquals(2.5f, StarsectorBitmapFontV1.lineTop(UiRect.hostBounds(2f, 4f, 100f, 14f), 17));
  }

  @Test
  void glyphBandIsCenteredOnTheDrawRectCenter() {
    UiRect bounds = UiRect.hostBounds(2f, 4f, 100f, 24f);
    float glyphTop = StarsectorBitmapFontV1.lineTop(bounds, 17) + 3f;
    assertEquals(16f, glyphTop + 11f * 0.5f);
  }

  @Test
  void scaledLineHeightRoundsUpSoFractionalBitmapFontsNeverClip() throws Exception {
    StarsectorBitmapFontV1 font = font(new HashMap<Integer, Object>(), 0.8f);

    assertEquals(13, font.scaledLineHeight());
  }

  @Test
  void fntTopLeftGlyphRectMapsToInvertedSpriteTextureY() {
    assertEquals(386f / 1024f, StarsectorBitmapFontV1.textureYForGlyph(621, 17, 1024), 0.000001f);
    assertEquals(13f / 1024f, StarsectorBitmapFontV1.textureYForGlyph(1001, 10, 1024), 0.000001f);
    assertEquals(0f, StarsectorBitmapFontV1.textureYForGlyph(0, 17, 0), 0.000001f);
  }

  @Test
  void defaultFontAliasResolvesToGameDefaultWithSafeFallback() {
    assertEquals(
        "graphics/fonts/insignia15LTaa.fnt",
        StarsectorBitmapFontV1.normalizeFontKey(
            "default", " graphics\\fonts\\insignia15LTaa.fnt "));
    assertEquals(
        "graphics/fonts/insignia15LTaa.fnt",
        StarsectorBitmapFontV1.normalizeFontKey("default", ""));
    assertEquals(
        "graphics/fonts/insignia15LTaa.fnt",
        StarsectorBitmapFontV1.normalizeFontKey("default", null));
    assertEquals(
        "insignia15LTaa", StarsectorBitmapFontV1.normalizeFontKey("insignia15LTaa", "ignored"));
  }

  @Test
  void defaultAliasScalesNativeFontToThemeBodySizeWhileExplicitFontStaysNative() {
    assertEquals(0.8f, StarsectorBitmapFontV1.renderScale(true, 15, 12), 0.000001f);
    assertEquals(1f, StarsectorBitmapFontV1.renderScale(false, 15, 12), 0.000001f);
    assertEquals(1f, StarsectorBitmapFontV1.renderScale(true, 15, 0), 0.000001f);
    assertEquals(1f, StarsectorBitmapFontV1.renderScale(true, 0, 12), 0.000001f);
  }

  @Test
  void primitiveGlyphTablePreservesWhitespaceFallbackAndSurrogateMeasurement() throws Exception {
    Map<Integer, Object> glyphs = new HashMap<Integer, Object>();
    glyphs.put(Integer.valueOf('?'), glyph(6));
    glyphs.put(Integer.valueOf('A'), glyph(10));
    glyphs.put(Integer.valueOf(0x4e2d), glyph(12));
    glyphs.put(Integer.valueOf(0x1f642), glyph(20));
    for (int codePoint = 0x200; codePoint < 0x280; codePoint++) {
      glyphs.put(Integer.valueOf(codePoint), glyph(1));
    }

    StarsectorBitmapFontV1 font = font(glyphs, 0.5f);

    assertTrue(font.supportsText("A \t\r\n\u4e2d\ud83d\ude42"));
    assertFalse(font.supportsText("B"));
    assertTrue(font.supportsText(""));
    assertTrue(font.supportsText(null));
    assertEquals(21f, font.measureWidth("A\u4e2d\ud83d\ude42"), 0.00001f);
    assertEquals(24f, font.measureWidth("AB\u4e2d\ud83d\ude42"), 0.00001f);
    assertEquals(0f, font.measureWidth(""), 0.00001f);
    assertThrows(NullPointerException.class, () -> font.measureWidth(null));
  }

  @Test
  void primitiveGlyphTableUsesEmptyAdvanceWhenQuestionMarkIsMissing() throws Exception {
    Map<Integer, Object> glyphs = new HashMap<Integer, Object>();
    glyphs.put(Integer.valueOf('A'), glyph(10));

    StarsectorBitmapFontV1 font = font(glyphs, 1f);

    assertTrue(font.supportsText("A "));
    assertFalse(font.supportsText("B"));
    assertEquals(10f, font.measureWidth("AB"), 0.00001f);
  }

  private static StarsectorBitmapFontV1 font(Map<Integer, Object> glyphs, float renderScale)
      throws Exception {
    Constructor<StarsectorBitmapFontV1> constructor =
        StarsectorBitmapFontV1.class.getDeclaredConstructor(
            String.class, String.class, int.class, int.class, int.class, float.class, Map.class);
    constructor.setAccessible(true);
    return constructor.newInstance(
        "graphics/fonts/test.fnt", "graphics/fonts/test.png", 128, 128, 16, renderScale, glyphs);
  }

  private static Object glyph(int xadvance) throws Exception {
    Class<?> glyphType =
        Class.forName(
            "org.sectorbourse.adapters.starsector.ui.render.StarsectorBitmapFontV1$GlyphV1");
    Constructor<?> constructor =
        glyphType.getDeclaredConstructor(
            int.class, int.class, int.class, int.class, int.class, int.class, int.class);
    constructor.setAccessible(true);
    return constructor.newInstance(0, 0, 1, 1, 0, 0, xadvance);
  }
}
