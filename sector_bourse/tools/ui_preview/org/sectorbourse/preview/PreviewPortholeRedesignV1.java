/*
 * 职责：离屏绘制“观景台”方案，包含大舷窗、玻璃流光、整体投射光影、状态带和右侧光影控制组件。
 * 输入/输出：中央与右侧逻辑边界输出 Java2D 示意像素；不读取游戏、运行时、存档或正式数据。
 * 边界：只用于方案评审；图中的星空是离线示意，运行时舷窗仍透明显示真实 Campaign 场景。
 * 最近修改：2026-12-29。
 */
package org.sectorbourse.preview;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;

/** 观景台页面预览；把舷窗当独立功能页而不是业务页剩余空间。 */
final class PreviewPortholeRedesignV1 {
  private PreviewPortholeRedesignV1() {}

  static void drawMain(Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.enableQuality(graphics);
    PreviewRedesignPrimitivesV1.backdrop(graphics, x, y, width, height);
    float pad = 8f;
    float panelX = x + pad;
    float panelY = y + pad;
    float panelW = Math.max(1f, width - pad * 2f);
    float panelH = Math.max(1f, height - pad * 2f);
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        panelX,
        panelY,
        panelW,
        panelH,
        PreviewRedesignPrimitivesV1.CARD_SOFT,
        PreviewRedesignPrimitivesV1.LINE);
    float statusH = 52f;
    float frameMargin = 20f;
    float holeX = panelX + frameMargin + 12f;
    float holeY = panelY + frameMargin + 10f;
    float holeW = Math.max(1f, panelW - (frameMargin + 12f) * 2f);
    float holeH = Math.max(1f, panelH - statusH - (frameMargin + 10f) - 22f);
    drawPorthole(graphics, holeX, holeY, holeW, holeH);
    drawAmbientProjection(graphics, panelX, panelY, panelW, panelH, holeX, holeY, holeW, holeH);
    drawStatusStrip(graphics, panelX + 14f, panelY + panelH - statusH + 6f, panelW - 28f, statusH - 12f);
  }

  static void drawControls(Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.enableQuality(graphics);
    PreviewRedesignPrimitivesV1.backdrop(graphics, x, y, width, height);
    float pad = 10f;
    float gap = 10f;
    float innerX = x + pad;
    float innerY = y + pad;
    float innerW = Math.max(1f, width - pad * 2f);
    float innerH = Math.max(1f, height - pad * 2f);
    float controlH = Math.max(292f, Math.min(344f, innerH * 0.42f));
    float envH = Math.max(150f, Math.min(188f, innerH * 0.22f));
    float presetH = Math.max(104f, innerH - controlH - envH - gap * 2f - 42f);
    drawControlPanel(graphics, innerX, innerY, innerW, controlH);
    drawEnvironmentPanel(graphics, innerX, innerY + controlH + gap, innerW, envH);
    drawPresetPanel(
        graphics, innerX, innerY + controlH + envH + gap * 2f, innerW, presetH);
    drawBackButton(graphics, innerX, innerY + innerH - 32f, innerW, 32f);
  }

  private static void drawPorthole(
      Graphics2D graphics, float x, float y, float width, float height) {
    float radius = Math.min(72f, Math.min(width, height) * 0.42f);
    RoundRectangle2D.Float outer =
        new RoundRectangle2D.Float(x - 18f, y - 18f, width + 36f, height + 36f, radius * 2f + 32f, radius * 2f + 32f);
    RoundRectangle2D.Float outerSoft =
        new RoundRectangle2D.Float(x - 9f, y - 9f, width + 18f, height + 18f, radius * 2f + 16f, radius * 2f + 16f);
    RoundRectangle2D.Float hole =
        new RoundRectangle2D.Float(x, y, width, height, radius * 2f, radius * 2f);
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      // 石墨窗框：外环先压暗，再用顶部到低部的亮暗反转表现金属倒角。
      Area frame = new Area(outer);
      frame.subtract(new Area(hole));
      g.setPaint(
          new GradientPaint(
              x,
              y - 18f,
              new Color(0xff8793a3),
              x,
              y + height + 18f,
              new Color(0xff2f3945)));
      g.fill(frame);
      g.setColor(new Color(0x66ffffff));
      g.setStroke(new BasicStroke(1.4f));
      g.draw(outerSoft);
      g.setColor(new Color(0xdd111821));
      g.setStroke(new BasicStroke(3.2f));
      g.draw(hole);

      // 舷窗内的示意星空：预览用，运行时由透明开口直接显示真实 Campaign 场景。
      Area oldClip = new Area(g.getClip());
      g.clip(hole);
      g.setPaint(
          new GradientPaint(
              x,
              y,
              new Color(0xff0b1420),
              x + width,
              y + height,
              new Color(0xff151f2c)));
      g.fill(hole);
      g.setPaint(
          new RadialGradientPaint(
              new Point2D.Float(x + width * 0.68f, y + height * 0.44f),
              Math.max(width, height) * 0.42f,
              new float[] {0f, 0.52f, 1f},
              new Color[] {
                new Color(0x66327d91),
                new Color(0x33234e73),
                new Color(0x00151f2c)
              }));
      g.fill(hole);
      g.setPaint(
          new RadialGradientPaint(
              new Point2D.Float(x + width * 0.26f, y + height * 0.58f),
              Math.max(width, height) * 0.36f,
              new float[] {0f, 0.48f, 1f},
              new Color[] {
                new Color(0x443e6f8f),
                new Color(0x221d405e),
                new Color(0x00151f2c)
              }));
      g.fill(hole);
      drawStars(g, x, y, width, height);
      drawPlanet(g, x + width * 0.79f, y + height * 0.40f, Math.min(width, height) * 0.28f);
      drawStationTrace(g, x + width * 0.24f, y + height * 0.58f, Math.min(width, height) * 0.10f);
      drawGlass(g, x, y, width, height, radius);
      g.setClip(oldClip);

      // 内圈密封条与高光。
      g.setColor(new Color(0xaa0a1118));
      g.setStroke(new BasicStroke(2.2f));
      g.draw(hole);
      g.setColor(new Color(0x88d8f3ff));
      g.setStroke(new BasicStroke(1.1f));
      g.draw(
          new RoundRectangle2D.Float(
              x + 3.5f,
              y + 3.5f,
              Math.max(1f, width - 7f),
              Math.max(1f, height - 7f),
              radius * 2f,
              radius * 2f));
      // 四角铆钉沿弧线落在窗框上。
      float diag = (radius + 10f) * 0.70710678f;
      drawRivet(g, x + radius - diag, y + radius - diag);
      drawRivet(g, x + width - radius + diag, y + radius - diag);
      drawRivet(g, x + radius - diag, y + height - radius + diag);
      drawRivet(g, x + width - radius + diag, y + height - radius + diag);
    } finally {
      g.dispose();
    }
  }

  private static void drawStars(Graphics2D graphics, float x, float y, float width, float height) {
    long state = 0x51a7c0deL;
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      for (int index = 0; index < 120; index++) {
        state = state * 6364136223846793005L + 1442695040888963407L;
        float nx = ((state >>> 20) & 0xFFFF) / 65535f;
        state = state * 6364136223846793005L + 1442695040888963407L;
        float ny = ((state >>> 20) & 0xFFFF) / 65535f;
        float size = index % 17 == 0 ? 2.1f : (index % 7 == 0 ? 1.4f : 0.9f);
        int alpha = index % 13 == 0 ? 190 : (index % 5 == 0 ? 130 : 72);
        g.setColor(new Color(222, 238, 255, alpha));
        g.fill(new Ellipse2D.Float(x + nx * width, y + ny * height, size, size));
      }
      // 远方恒星与一条很淡的星云带。
      g.setColor(new Color(255, 255, 255, 235));
      g.fill(new Ellipse2D.Float(x + width * 0.67f, y + height * 0.24f, 3.2f, 3.2f));
      g.setColor(new Color(150, 225, 240, 40));
      Path2D.Float dust = new Path2D.Float();
      dust.moveTo(x, y + height * 0.78f);
      dust.curveTo(
          x + width * 0.28f,
          y + height * 0.52f,
          x + width * 0.52f,
          y + height * 0.55f,
          x + width,
          y + height * 0.20f);
      dust.lineTo(x + width, y + height * 0.34f);
      dust.curveTo(
          x + width * 0.60f,
          y + height * 0.63f,
          x + width * 0.26f,
          y + height * 0.63f,
          x,
          y + height * 0.88f);
      dust.closePath();
      g.fill(dust);
    } finally {
      g.dispose();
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
              new Color(0xff4c7b88),
              cx + radius * 0.6f,
              cy + radius,
              new Color(0xff121d2b)));
      g.fill(planet);
      g.setPaint(
          new GradientPaint(
              cx - radius,
              cy - radius,
              new Color(0x55283f4d),
              cx + radius,
              cy + radius,
              new Color(0x00000000)));
      g.fill(planet);
      g.setColor(new Color(0x55cbe8ee));
      g.setStroke(new BasicStroke(1.1f));
      g.draw(
          new Ellipse2D.Float(
              cx - radius + 2f, cy - radius + 2f, radius * 2f - 4f, radius * 2f - 4f));
    } finally {
      g.dispose();
    }
  }

  private static void drawStationTrace(Graphics2D graphics, float x, float y, float size) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(new Color(0xbb6f8294));
      g.setStroke(new BasicStroke(1.2f));
      g.drawLine(Math.round(x - size), Math.round(y), Math.round(x + size), Math.round(y));
      g.drawLine(Math.round(x), Math.round(y - size * 0.55f), Math.round(x), Math.round(y + size * 0.55f));
      g.fill(new RoundRectangle2D.Float(x - 2f, y - 2f, 4f, 4f, 4f, 4f));
      g.setColor(new Color(0x88ffcf7a));
      g.fill(new Ellipse2D.Float(x + size * 0.46f, y - 3f, 2.5f, 2.5f));
    } finally {
      g.dispose();
    }
  }

  private static void drawGlass(
      Graphics2D graphics, float x, float y, float width, float height, float radius) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setComposite(AlphaComposite.SrcOver.derive(1f));
      RoundRectangle2D.Float glass =
          new RoundRectangle2D.Float(x, y, width, height, radius * 2f, radius * 2f);
      g.setColor(new Color(115, 200, 211, 18));
      g.fill(glass);
      // 斜向流光：宽而淡的冷白主带 + 更窄的暖色副带。
      g.setPaint(
          new LinearGradientPaint(
              new Point2D.Float(x + width * 0.18f, y + height),
              new Point2D.Float(x + width * 0.66f, y),
              new float[] {0f, 0.44f, 0.53f, 0.62f, 1f},
              new Color[] {
                new Color(255, 255, 255, 0),
                new Color(220, 246, 255, 0),
                new Color(230, 249, 255, 48),
                new Color(220, 246, 255, 0),
                new Color(255, 255, 255, 0)
              }));
      g.fill(glass);
      g.setPaint(
          new LinearGradientPaint(
              new Point2D.Float(x + width * 0.55f, y + height),
              new Point2D.Float(x + width * 0.82f, y),
              new float[] {0f, 0.45f, 0.5f, 0.55f, 1f},
              new Color[] {
                new Color(255, 231, 180, 0),
                new Color(255, 231, 180, 0),
                new Color(255, 231, 180, 26),
                new Color(255, 231, 180, 0),
                new Color(255, 255, 255, 0)
              }));
      g.fill(glass);
      // 左上边缘的固定弧形反光，让玻璃有厚度但不盖住星空。
      g.setColor(new Color(255, 255, 255, 44));
      g.setStroke(new BasicStroke(4.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      Path2D.Float arc = new Path2D.Float();
      arc.moveTo(x + width * 0.11f, y + height * 0.24f);
      arc.curveTo(
          x + width * 0.18f,
          y + height * 0.08f,
          x + width * 0.34f,
          y + height * 0.04f,
          x + width * 0.46f,
          y + height * 0.06f);
      g.draw(arc);
      g.setColor(new Color(6, 14, 24, 42));
      g.setStroke(new BasicStroke(12f));
      g.draw(
          new RoundRectangle2D.Float(
              x + 4f, y + 4f, Math.max(1f, width - 8f), Math.max(1f, height - 8f), radius * 2f, radius * 2f));
    } finally {
      g.dispose();
    }
  }

  private static void drawRivet(Graphics2D graphics, float cx, float cy) {
    PreviewRedesignPrimitivesV1.progressBar(
        graphics, cx - 2.8f, cy - 2.8f, 5.6f, 5.6f, 1d, new Color(0xff697685), new Color(0xff202832));
    PreviewRedesignPrimitivesV1.progressBar(
        graphics, cx - 1.7f, cy - 1.7f, 2.4f, 2.4f, 1d, new Color(0xffd8e0e8), new Color(0xffd8e0e8));
  }

  private static void drawAmbientProjection(
      Graphics2D graphics,
      float panelX,
      float panelY,
      float panelW,
      float panelH,
      float holeX,
      float holeY,
      float holeW,
      float holeH) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      // 主光源从右上方斜投，在面板和窗框上留下一层极薄暖冷混合反光。
      Path2D.Float beam = new Path2D.Float();
      beam.moveTo(panelX + panelW * 0.68f, panelY);
      beam.lineTo(panelX + panelW * 0.89f, panelY);
      beam.lineTo(panelX + panelW * 0.36f, panelY + panelH);
      beam.lineTo(panelX + panelW * 0.15f, panelY + panelH);
      beam.closePath();
      g.setPaint(
          new LinearGradientPaint(
              new Point2D.Float(panelX + panelW, panelY),
              new Point2D.Float(panelX + panelW * 0.1f, panelY + panelH),
              new float[] {0f, 0.44f, 0.62f, 1f},
              new Color[] {
                new Color(255, 255, 255, 0),
                new Color(236, 246, 255, 18),
                new Color(255, 231, 188, 10),
                new Color(255, 255, 255, 0)
              }));
      g.fill(beam);
      // 窗框上缘一条被主光照亮的窄边。
      g.setColor(new Color(255, 255, 255, 82));
      g.setStroke(new BasicStroke(1.6f));
      RoundRectangle2D.Float rim =
          new RoundRectangle2D.Float(
              holeX - 17f,
              holeY - 17f,
              holeW + 34f,
              holeH + 34f,
              Math.min(150f, Math.min(holeW, holeH) * 0.84f),
              Math.min(150f, Math.min(holeW, holeH) * 0.84f));
      g.draw(rim);
    } finally {
      g.dispose();
    }
  }

  private static void drawStatusStrip(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        x,
        y,
        width,
        height,
        new Color(0xeeffffff),
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    float segmentW = width / 3f;
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "当前星系",
        x + 14f,
        y + 16f,
        110f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "玛雅苏拉",
        x + 14f,
        y + 34f,
        110f,
        PreviewRedesignPrimitivesV1.font(13, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.hairline(
        graphics, x + segmentW, y + 8f, x + segmentW, y + height - 8f, PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "本地市场",
        x + segmentW + 14f,
        y + 16f,
        110f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "深锚站 · 正常交易",
        x + segmentW + 14f,
        y + 34f,
        150f,
        PreviewRedesignPrimitivesV1.font(13, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.hairline(
        graphics,
        x + segmentW * 2f,
        y + 8f,
        x + segmentW * 2f,
        y + height - 8f,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "游戏时间",
        x + segmentW * 2f + 14f,
        y + 16f,
        110f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "206-03-26 · 12:21",
        x + segmentW * 2f + 14f,
        y + 34f,
        160f,
        PreviewRedesignPrimitivesV1.font(13, true),
        PreviewRedesignPrimitivesV1.TEXT);
  }

  private static void drawControlPanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "观景控制",
        x + 14f,
        y + 25f,
        90f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "舷窗模式",
        x + width - 74f,
        y + 10f,
        60f,
        22f,
        PreviewRedesignPrimitivesV1.ACCENT_SOFT,
        null,
        PreviewRedesignPrimitivesV1.ACCENT,
        false);
    drawSlider(graphics, x + 14f, y + 52f, width - 28f, "玻璃反光", 0.68, "68%");
    drawSlider(graphics, x + 14f, y + 96f, width - 28f, "流光速度", 0.42, "42%");
    drawSlider(graphics, x + 14f, y + 140f, width - 28f, "场景视差", 0.55, "55%");
    drawToggle(graphics, x + 14f, y + 180f, width - 28f, "动态光影", true);
    drawToggle(graphics, x + 14f, y + 212f, width - 28f, "窗框高光", true);
    drawToggle(graphics, x + 14f, y + 244f, width - 28f, "夜间柔光", false);
  }

  private static void drawSlider(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      String label,
      double value,
      String valueText) {
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x,
        y + 13f,
        90f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        valueText,
        x + width,
        y + 13f,
        48f,
        PreviewRedesignPrimitivesV1.font(11, true),
        PreviewRedesignPrimitivesV1.TEXT);
    float trackX = x;
    float trackY = y + 22f;
    float trackW = width;
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        trackX,
        trackY,
        trackW,
        5f,
        value,
        PreviewRedesignPrimitivesV1.LINE_SOFT,
        PreviewRedesignPrimitivesV1.ACCENT);
    float knobX = trackX + trackW * (float) value;
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        knobX - 6f,
        trackY - 4f,
        12f,
        12f,
        1d,
        PreviewRedesignPrimitivesV1.ACCENT,
        new Color(0xfff7fbff));
  }

  private static void drawToggle(
      Graphics2D graphics, float x, float y, float width, String label, boolean enabled) {
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x,
        y + 15f,
        width - 48f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.TEXT);
    float switchX = x + width - 38f;
    float switchY = y + 2f;
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        switchX,
        switchY,
        36f,
        18f,
        1d,
        enabled ? PreviewRedesignPrimitivesV1.ACCENT : new Color(0xffd5dbe5),
        enabled ? PreviewRedesignPrimitivesV1.ACCENT : new Color(0xffd5dbe5));
    float knobX = enabled ? switchX + 20f : switchX + 2f;
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        knobX,
        switchY + 2f,
        14f,
        14f,
        1d,
        Color.WHITE,
        Color.WHITE);
  }

  private static void drawEnvironmentPanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD_ALT,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "环境",
        x + 14f,
        y + 25f,
        70f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    drawInfoRow(graphics, x + 14f, y + 46f, width - 28f, "星系", "玛雅苏拉");
    drawInfoRow(graphics, x + 14f, y + 74f, width - 28f, "停泊点", "深锚站");
    drawInfoRow(graphics, x + 14f, y + 102f, width - 28f, "窗外面", "深空航道");
    drawInfoRow(graphics, x + 14f, y + 130f, width - 28f, "环境光", "冷白 · 自动");
  }

  private static void drawInfoRow(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      String label,
      String value) {
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x,
        y + 12f,
        width * 0.48f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        value,
        x + width,
        y + 13f,
        width * 0.50f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.hairline(
        graphics, x, y + 21f, x + width, y + 21f, PreviewRedesignPrimitivesV1.LINE_SOFT);
  }

  private static void drawPresetPanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "玻璃色调",
        x + 14f,
        y + 25f,
        90f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    String[] labels = {"冷白", "暖金", "舰桥"};
    Color[] swatches = {
      new Color(0xffb8dce7), new Color(0xffe7c88e), new Color(0xff74879e)
    };
    float gap = 8f;
    float tileW = (width - 28f - gap * 2f) / 3f;
    for (int index = 0; index < 3; index++) {
      float tileX = x + 14f + index * (tileW + gap);
      float tileY = y + 42f;
      PreviewRedesignPrimitivesV1.panelSoft(
          graphics,
          tileX,
          tileY,
          tileW,
          Math.max(42f, height - 58f),
          index == 0 ? PreviewRedesignPrimitivesV1.ACCENT_SOFT : PreviewRedesignPrimitivesV1.CARD_SOFT,
          index == 0 ? new Color(0x551d4ed8) : PreviewRedesignPrimitivesV1.LINE_SOFT);
      PreviewRedesignPrimitivesV1.progressBar(
          graphics,
          tileX + 9f,
          tileY + 9f,
          20f,
          20f,
          1d,
          swatches[index],
          swatches[index]);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          labels[index],
          tileX + 35f,
          tileY + 18f,
          tileW - 42f,
          PreviewRedesignPrimitivesV1.font(11, true),
          index == 0 ? PreviewRedesignPrimitivesV1.ACCENT : PreviewRedesignPrimitivesV1.TEXT);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          index == 0 ? "选中" : "预设",
          tileX + 35f,
          tileY + 34f,
          tileW - 42f,
          PreviewRedesignPrimitivesV1.font(10, false),
          PreviewRedesignPrimitivesV1.MUTED);
    }
  }

  private static void drawBackButton(
      Graphics2D graphics, float x, float y, float width, float height) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(PreviewRedesignPrimitivesV1.CARD_SOFT);
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 12f, 12f));
      g.setColor(PreviewRedesignPrimitivesV1.LINE);
      g.setStroke(new BasicStroke(1f));
      g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, 12f, 12f));
      PreviewRedesignPrimitivesV1.textBox(
          g,
          "返回交易终端",
          x + 6f,
          y,
          width - 12f,
          height,
          PreviewRedesignPrimitivesV1.font(12, true),
          PreviewRedesignPrimitivesV1.ACCENT,
          1);
    } finally {
      g.dispose();
    }
  }
}
