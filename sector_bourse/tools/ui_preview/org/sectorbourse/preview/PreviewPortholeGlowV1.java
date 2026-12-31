/*
 * 职责：在 Java2D 预览的舷窗内绘制共享内缘折光与椭圆反光，保持与运行时相同的几何和透明度。
 * 边界：只消费共享几何、主题色与设置倍率，不读取业务状态，也不绘制整块白色滤镜或金属框。
 */
package org.sectorbourse.preview;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;

final class PreviewPortholeGlowV1 {
  private PreviewPortholeGlowV1() {}

  /**
   * 沿开口内缘叠五层由宽到窄的圆角环带。
   *
   * <p>所有环带都只覆盖边框附近，最深处不超过 28px；中心区域保持透明，因此预览与运行时都不会 出现“整块玻璃蒙一层颜色”的滤镜感。染色使用当前玻璃色调，换色会真实反映在边缘折光上。
   */
  static void paintEdgeGlow(
      Graphics2D graphics,
      UiRect hole,
      float radius,
      Color tintColor,
      long animationTimeNanos,
      float multiplier) {
    if (graphics == null
        || hole == null
        || !hole.isPositive()
        || tintColor == null
        || !(multiplier > 0f)) {
      return;
    }
    float outerInset = 0.8f;
    for (int layer = 0; layer < TradingWorkstationPortholeV1.GLASS_EDGE_GLOW_LAYERS; layer++) {
      float inset =
          TradingWorkstationPortholeV1.glassEdgeGlowInset(layer, hole.width(), hole.height());
      float alpha =
          multiplier * TradingWorkstationPortholeV1.glassEdgeGlowAlpha(layer, animationTimeNanos);
      float innerInset = outerInset + inset;
      float innerWidth = hole.width() - innerInset * 2f;
      float innerHeight = hole.height() - innerInset * 2f;
      if (!(alpha > 0f) || !(innerWidth > 1f) || !(innerHeight > 1f)) {
        continue;
      }
      RoundRectangle2D.Float outer =
          new RoundRectangle2D.Float(
              hole.x() + outerInset,
              hole.y() + outerInset,
              Math.max(1f, hole.width() - outerInset * 2f),
              Math.max(1f, hole.height() - outerInset * 2f),
              Math.max(0f, radius - outerInset) * 2f,
              Math.max(0f, radius - outerInset) * 2f);
      RoundRectangle2D.Float inner =
          new RoundRectangle2D.Float(
              hole.x() + innerInset,
              hole.y() + innerInset,
              innerWidth,
              innerHeight,
              Math.max(0f, radius - innerInset) * 2f,
              Math.max(0f, radius - innerInset) * 2f);
      Path2D.Float ring = new Path2D.Float(Path2D.WIND_EVEN_ODD);
      ring.append(outer, false);
      ring.append(inner, false);
      graphics.setColor(withAlpha(tintColor, alpha));
      graphics.fill(ring);
    }
  }

  /**
   * 绘制共享椭圆反光。
   *
   * <p>每枚反光按设置倍率缩放峰值透明度；四层同心椭圆使用共享轮廓，外层用环境冷光、内层用 反光核心色。局部椭圆只覆盖自身大小，不会把整窗洗白。
   */
  static void paint(Graphics2D graphics, float[] glints, int count, float reflectionMultiplier) {
    if (graphics == null || glints == null || count <= 0 || !(reflectionMultiplier > 0f)) {
      return;
    }
    Color outer = new Color(TradingWorkstationPaletteV1.FLOW_LIGHT);
    Color core = new Color(TradingWorkstationPaletteV1.FLOW_CORE);
    float[] vertices = new float[TradingWorkstationPortholeV1.GLASS_GLINT_VERTEX_FLOATS];
    for (int index = 0; index < count; index++) {
      int offset = index * TradingWorkstationPortholeV1.GLASS_REFLECTION_STRIDE;
      float centerX = glints[offset];
      float centerY = glints[offset + 1];
      float halfLength = glints[offset + 2];
      float halfWidth = glints[offset + 3];
      float angleRadians = glints[offset + 4];
      float peakAlpha =
          Math.max(
              0f,
              Math.min(1f, glints[offset + 5] * Math.max(0f, Math.min(1f, reflectionMultiplier))));
      if (!(peakAlpha > 0f)) {
        continue;
      }
      for (int layer = 0; layer < TradingWorkstationPortholeV1.GLASS_GLINT_LAYERS; layer++) {
        float alpha =
            Math.max(
                0f,
                Math.min(
                    1f,
                    peakAlpha * TradingWorkstationPortholeV1.glassGlintLayerAlphaFactor(layer)));
        if (!(alpha > 0f)) {
          continue;
        }
        int floatCount =
            TradingWorkstationPortholeV1.writeGlassGlintLayerVertices(
                centerX, centerY, halfLength, halfWidth, angleRadians, layer, vertices);
        Path2D.Float path = new Path2D.Float();
        path.moveTo(vertices[2], vertices[3]);
        for (int point = 4; point < floatCount; point += 2) {
          path.lineTo(vertices[point], vertices[point + 1]);
        }
        path.closePath();
        graphics.setColor(
            withAlpha(
                TradingWorkstationPortholeV1.glassGlintLayerUsesCore(layer) ? core : outer, alpha));
        graphics.fill(path);
      }
    }
  }

  private static Color withAlpha(Color base, float alpha) {
    int alphaByte = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
    return new Color(base.getRed(), base.getGreen(), base.getBlue(), alphaByte);
  }
}
