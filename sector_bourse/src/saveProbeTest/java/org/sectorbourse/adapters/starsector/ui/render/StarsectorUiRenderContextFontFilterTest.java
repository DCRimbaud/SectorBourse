/*
 * 测试职责：锁定位图字体在整数与非整数工作台缩放下的纹理过滤选择。
 * 边界：只验证过滤策略，不启动 OpenGL 上下文或读取游戏资源。
 */
package org.sectorbourse.adapters.starsector.ui.render;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

class StarsectorUiRenderContextFontFilterTest {
  @Test
  void integerScaleKeepsNearestAndFractionalScaleUsesLinearFiltering() {
    assertEquals(GL11.GL_NEAREST, StarsectorUiRenderContext.fontTextureFilter(1f));
    assertEquals(GL11.GL_NEAREST, StarsectorUiRenderContext.fontTextureFilter(2f));
    assertEquals(GL11.GL_LINEAR, StarsectorUiRenderContext.fontTextureFilter(0.92f));
    assertEquals(GL11.GL_LINEAR, StarsectorUiRenderContext.fontTextureFilter(1.25f));
  }
}
