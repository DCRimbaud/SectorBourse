/*
 * 测试职责：锁定逻辑字号缩放参与位图字体纹理过滤，防止工作台整数倍缩放把小数逻辑字号按最近邻抽样。
 * 边界：只核对生产源码接线，不启动 OpenGL 或游戏；真实像素观感仍需实机截图验证。
 */
package org.sectorbourse.adapters.starsector.ui.render;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

class UiFontRasterContractTest {
  /**
   * 字体清晰度属于跨“逻辑字号 → 字形批绘 → OpenGL 过滤”的契约，而离线 JVM 没有游戏 GL 上下文。 测试直接锁定生产源码中不可退化的两段接线：字形必须交出真实
   * renderScale，渲染上下文必须把 它与工作台 contentScale 相乘后再选择最近邻或线性过滤。任何一段退回旧写法都会重新触发 default12
   * 在整数工作台缩放下发糊的问题，因此这里失败时优先检查这两条调用链。
   */
  @Test
  void bitmapGlyphBatchCombinesLogicalRenderScaleWithWorkstationContentScale() throws Exception {
    String context =
        new String(
            Files.readAllBytes(
                Paths.get(
                    "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/render/"
                        + "StarsectorUiRenderContext.java")),
            StandardCharsets.UTF_8);
    String font =
        new String(
            Files.readAllBytes(
                Paths.get(
                    "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/render/"
                        + "StarsectorBitmapFontV1.java")),
            StandardCharsets.UTF_8);

    assertTrue(context.contains("fontTextureFilter(contentScale * safeTextureScale)"));
    assertFalse(
        context.contains("int fontFilter = fontTextureFilter(contentScale);"),
        "font filter must not ignore logical renderScale");
    assertTrue(font.contains("context.drawSpriteRegionsAtHost("));
    assertTrue(font.contains("regionScratch, regionCount, argb, opacity, renderScale"));
  }
}
