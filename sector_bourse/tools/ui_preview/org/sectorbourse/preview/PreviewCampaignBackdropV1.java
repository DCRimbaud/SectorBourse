/*
 * 职责：在离线预览的透明工作台背后绘制固定的星区地图场景，用来验证半透明面板、纹理和舷窗效果。
 * 输入/输出：工作台逻辑尺寸输出 Java2D 背景像素；不读取游戏、存档、运行时或真实 Campaign 场景。
 * 边界：只用于预览，不可作为实机地图、透明度或裁剪性能证据。
 * 失败语义：无；所有图形由确定性常量生成。
 */
package org.sectorbourse.preview;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** 预览专用星区地图底景，只用于让透明层级可见。 */
final class PreviewCampaignBackdropV1 {
  private PreviewCampaignBackdropV1() {}

  static void draw(
      Graphics2D graphics, TradingWorkstationLayoutV1 layout, long animationTimeNanos) {
    float width = Math.max(1f, layout.header().width());
    float height = Math.max(1f, layout.windowHeight());
    float radius =
        Math.min(
            TradingWorkstationChromeV1.OUTER_RADIUS,
            Math.min(width, height) * 0.5f);
    RoundRectangle2D.Float window =
        new RoundRectangle2D.Float(0f, 0f, width, height, radius * 2f, radius * 2f);
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.clip(window);
      g.setPaint(
          new LinearGradientPaint(
              new Point2D.Float(0f, 0f),
              new Point2D.Float(width, height),
              new float[] {0f, 0.48f, 1f},
              new Color[] {
                new Color(0xff07111d),
                new Color(0xff10283a),
                new Color(0xff1d2030)
              }));
      g.fillRect(0, 0, Math.round(width), Math.round(height));
      g.setPaint(
          new RadialGradientPaint(
              new Point2D.Float(width * 0.18f, height * 0.24f),
              Math.max(width, height) * 0.56f,
              new float[] {0f, 0.45f, 1f},
              new Color[] {
                new Color(0x5540a7b6),
                new Color(0x2a245d6f),
                new Color(0x0010283a)
              }));
      g.fillRect(0, 0, Math.round(width), Math.round(height));
      g.setPaint(
          new RadialGradientPaint(
              new Point2D.Float(width * 0.77f, height * 0.62f),
              Math.max(width, height) * 0.44f,
              new float[] {0f, 0.5f, 1f},
              new Color[] {
                new Color(0x55aa603a),
                new Color(0x2a403654),
                new Color(0x001d2030)
              }));
      g.fillRect(0, 0, Math.round(width), Math.round(height));
      drawStars(g, width, height, animationTimeNanos);
      drawPlanet(g, width * 0.91f, height * 0.85f, Math.min(width, height) * 0.21f);
      drawRoutes(g, width, height);
      g.setPaint(
          new GradientPaint(
              0f,
              0f,
              new Color(255, 255, 255, 18),
              0f,
              height,
              new Color(0, 0, 0, 52)));
      g.fillRect(0, 0, Math.round(width), Math.round(height));
    } finally {
      g.dispose();
    }
  }

  private static void drawStars(
      Graphics2D graphics, float width, float height, long animationTimeNanos) {
    long state = 0x4d3c2b1a98765431L ^ (animationTimeNanos >>> 20);
    for (int index = 0; index < 180; index++) {
      state = state * 6364136223846793005L + 1442695040888963407L;
      float nx = ((state >>> 20) & 0xffff) / 65535f;
      state = state * 6364136223846793005L + 1442695040888963407L;
      float ny = ((state >>> 20) & 0xffff) / 65535f;
      float size = index % 23 == 0 ? 2.2f : index % 7 == 0 ? 1.3f : 0.8f;
      int alpha = index % 11 == 0 ? 165 : index % 4 == 0 ? 110 : 62;
      graphics.setColor(new Color(215, 236, 248, alpha));
      graphics.fill(new Ellipse2D.Float(nx * width, ny * height, size, size));
    }
  }

  private static void drawPlanet(Graphics2D graphics, float cx, float cy, float radius) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      Ellipse2D.Float planet =
          new Ellipse2D.Float(cx - radius, cy - radius, radius * 2f, radius * 2f);
      g.setPaint(
          new GradientPaint(
              cx - radius,
              cy - radius,
              new Color(0xff274d5d),
              cx + radius,
              cy + radius,
              new Color(0xff070d16)));
      g.fill(planet);
      g.setColor(new Color(0x44b9e1e6));
      g.setStroke(new BasicStroke(1.1f));
      g.draw(
          new Ellipse2D.Float(
              cx - radius + 2f, cy - radius + 2f, radius * 2f - 4f, radius * 2f - 4f));
    } finally {
      g.dispose();
    }
  }

  private static void drawRoutes(Graphics2D graphics, float width, float height) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setStroke(new BasicStroke(1f));
      float[][] nodes = {
        {0.10f, 0.64f},
        {0.26f, 0.46f},
        {0.42f, 0.58f},
        {0.57f, 0.34f},
        {0.70f, 0.50f},
        {0.84f, 0.27f},
        {0.34f, 0.80f},
        {0.63f, 0.76f}
      };
      int[][] edges = {
        {0, 1}, {1, 2}, {2, 3}, {3, 4}, {4, 5}, {1, 6}, {6, 7}, {7, 4}, {2, 7}
      };
      for (int index = 0; index < edges.length; index++) {
        float[] from = nodes[edges[index][0]];
        float[] to = nodes[edges[index][1]];
        g.setColor(index % 3 == 0 ? new Color(0x447ad0c6) : new Color(0x337fa9d8));
        g.drawLine(
            Math.round(from[0] * width),
            Math.round(from[1] * height),
            Math.round(to[0] * width),
            Math.round(to[1] * height));
      }
      for (float[] node : nodes) {
        float x = node[0] * width;
        float y = node[1] * height;
        g.setColor(new Color(0x6666d8cf));
        g.fill(new Ellipse2D.Float(x - 2.2f, y - 2.2f, 4.4f, 4.4f));
        g.setColor(new Color(0x44ffffff));
        g.fill(new Ellipse2D.Float(x - 0.9f, y - 0.9f, 1.8f, 1.8f));
      }
    } finally {
      g.dispose();
    }
  }
}
