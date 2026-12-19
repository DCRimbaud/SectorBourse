/*
 * 测试职责：验证 BMFont 行盒、默认字体解析与图集 UV 翻转，并与宿主绘制语义一致。
 * 边界：只测试纯几何，不加载游戏全局对象、字体纹理或正式存档。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.adapters.starsector.ui.render;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
