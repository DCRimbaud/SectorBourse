/*
 * 职责：为 Java2D 预览提供唯一的透明开口、模拟星空和装甲窗框宿主适配。
 * 数据流：生产视图测出的 UiRect 开口 + PortholeVisualSettingsV1 → 前端像素。
 * 不变量：不绘制玻璃染色膜或假流动反光；边框层级、准星和方位刻度与实机共享同一设置。
 * 边界：模拟星空只替代离线无法访问的 Campaign 背景，不创建页面、按钮或输入命中。
 * 失败语义：空 Graphics2D、非正开口直接忽略，非法设置由生产设置对象在构造期拒绝。
 */
package org.sectorbourse.preview;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.util.Random;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.ui.PortholeVisualSettingsV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;

/** 预览侧唯一的舷窗环境适配器；不再承载玻璃色调或流动反光。 */
final class PreviewPortholeEnvironmentV1 {
  private static final long STAR_SEED = 0x5A17D00DL;

  private PreviewPortholeEnvironmentV1() {}

  /** 在已绘制页面上开出透明窗口；小舷窗不显示观测辅助线。 */
  static void paintPassThrough(Graphics2D graphics, UiRect hole, long animationTimeNanos) {
    paint(graphics, hole, animationTimeNanos, PortholeVisualSettingsV1.defaults(), true, false);
  }

  /** 观景台绘制模拟星空与可选观测辅助；静态边框在动画关闭时也保持完整。 */
  static void paintDeck(
      Graphics2D graphics,
      UiRect hole,
      long animationTimeNanos,
      PortholeVisualSettingsV1 settings) {
    paint(graphics, hole, animationTimeNanos, settings, false, true);
  }

  private static void paint(
      Graphics2D graphics,
      UiRect hole,
      long animationTimeNanos,
      PortholeVisualSettingsV1 settings,
      boolean clearOpening,
      boolean paintSpaceBackdrop) {
    if (graphics == null || hole == null || !hole.isPositive() || settings == null) {
      return;
    }
    float radius = TradingWorkstationPortholeV1.openingRadius(hole.width(), hole.height());
    RoundRectangle2D.Float opening =
        new RoundRectangle2D.Float(
            hole.x(), hole.y(), hole.width(), hole.height(), radius * 2f, radius * 2f);
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      if (clearOpening) {
        Graphics2D clear = (Graphics2D) g.create();
        try {
          clear.setComposite(AlphaComposite.Clear);
          clear.fill(opening);
        } finally {
          clear.dispose();
        }
      }
      if (paintSpaceBackdrop) {
        paintSpaceBackdrop(g, hole, opening);
      }
      paintFrame(g, hole, radius, settings, animationTimeNanos, paintSpaceBackdrop);
      if (paintSpaceBackdrop) {
        paintObservationAids(g, hole, radius, settings, animationTimeNanos);
      }
    } finally {
      g.dispose();
    }
  }

  /** 离线星空只在观景台开口内出现，不覆盖窗框和右侧控件。 */
  private static void paintSpaceBackdrop(
      Graphics2D graphics, UiRect hole, RoundRectangle2D opening) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.clip(opening);
      g.setPaint(
          new GradientPaint(
              hole.x(),
              hole.y(),
              new Color(22, 58, 86),
              hole.right(),
              hole.bottom(),
              new Color(6, 18, 32)));
      g.fillRect(
          Math.round(hole.x()),
          Math.round(hole.y()),
          Math.round(hole.width()),
          Math.round(hole.height()));

      Path2D.Float nebula = new Path2D.Float();
      nebula.moveTo(hole.x() + hole.width() * 0.02f, hole.y() + hole.height() * 0.88f);
      nebula.lineTo(hole.x() + hole.width() * 0.58f, hole.y() + hole.height() * 0.12f);
      nebula.lineTo(hole.x() + hole.width() * 0.82f, hole.y() + hole.height() * 0.06f);
      nebula.lineTo(hole.x() + hole.width() * 0.28f, hole.y() + hole.height() * 1.02f);
      nebula.closePath();
      g.setPaint(
          new GradientPaint(
              hole.x(),
              hole.bottom(),
              new Color(70, 139, 183, 74),
              hole.right(),
              hole.y(),
              new Color(35, 66, 118, 12)));
      g.fill(nebula);

      int stars = Math.max(45, Math.min(150, Math.round(hole.width() * hole.height() / 9000f)));
      Random random = new Random(STAR_SEED);
      for (int index = 0; index < stars; index++) {
        float x = hole.x() + random.nextFloat() * hole.width();
        float y = hole.y() + random.nextFloat() * hole.height();
        float size = 0.7f + random.nextFloat() * 1.5f;
        int alpha = 46 + random.nextInt(128);
        g.setColor(new Color(194 + random.nextInt(50), 216 + random.nextInt(34), 246, alpha));
        g.fill(new Ellipse2D.Float(x, y, size, size));
      }

      float planetRadius = Math.min(hole.width(), hole.height()) * 0.245f;
      float planetX = hole.x() + hole.width() * 0.735f;
      float planetY = hole.y() + hole.height() * 0.49f;
      Ellipse2D.Float planet =
          new Ellipse2D.Float(
              planetX - planetRadius, planetY - planetRadius, planetRadius * 2f, planetRadius * 2f);
      g.setPaint(
          new RadialGradientPaint(
              new Point2D.Float(planetX - planetRadius * 0.35f, planetY - planetRadius * 0.40f),
              planetRadius * 1.6f,
              new float[] {0f, 0.60f, 1f},
              new Color[] {
                new Color(55, 93, 103, 200), new Color(24, 52, 68, 196), new Color(8, 24, 38, 214)
              }));
      g.fill(planet);
      g.setColor(new Color(171, 219, 239, 128));
      g.setStroke(new BasicStroke(1.2f));
      g.draw(planet);
    } finally {
      g.dispose();
    }
  }

  /** 与实机共享的装甲框：标准两层线、强化额外冷蓝外沿和内侧高光，不使用玻璃滤镜。 */
  private static void paintFrame(
      Graphics2D graphics,
      UiRect hole,
      float radius,
      PortholeVisualSettingsV1 settings,
      long animationTimeNanos,
      boolean deck) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      float strength = deck ? Math.max(0.35f, Math.min(1.8f, settings.frameGlowMultiplier())) : 1f;
      float breathing =
          0.94f + 0.06f * TradingWorkstationPortholeV1.breathingPhase(animationTimeNanos);
      float rimStrength = strength * breathing;
      float band =
          TradingWorkstationPortholeV1.FRAME_BAND + (settings.reinforcedFrame() ? 1.5f : 0f);
      RoundRectangle2D.Float outerBand =
          new RoundRectangle2D.Float(
              hole.x() - band,
              hole.y() - band,
              hole.width() + band * 2f,
              hole.height() + band * 2f,
              (radius + band) * 2f,
              (radius + band) * 2f);
      Area ring = new Area(outerBand);
      ring.subtract(
          new Area(
              new RoundRectangle2D.Float(
                  hole.x(), hole.y(), hole.width(), hole.height(), radius * 2f, radius * 2f)));
      g.setPaint(
          new GradientPaint(
              0f,
              hole.y() - band,
              new Color(
                  TradingWorkstationPaletteV1.mixRgb(
                      TradingWorkstationPaletteV1.ARMOR_RIM,
                      TradingWorkstationPaletteV1.ARMOR_HIGHLIGHT,
                      0.16f)),
              0f,
              hole.bottom() + band,
              new Color(
                  TradingWorkstationPaletteV1.mixRgb(
                      TradingWorkstationPaletteV1.ARMOR_RIM,
                      TradingWorkstationPaletteV1.ARMOR_SHADE,
                      0.42f))));
      g.fill(ring);

      g.setStroke(new BasicStroke(1.2f));
      g.setColor(new Color(TradingWorkstationPaletteV1.SHELL_CHASSIS));
      g.draw(
          new RoundRectangle2D.Float(
              hole.x() - 0.4f,
              hole.y() - 0.4f,
              hole.width() + 0.8f,
              hole.height() + 0.8f,
              radius * 2f,
              radius * 2f));
      float outer = TradingWorkstationPortholeV1.FRAME_OUTER_OFFSET;
      g.setColor(withAlpha(TradingWorkstationPaletteV1.FLOW_CORE, 0.34f * rimStrength));
      g.setStroke(new BasicStroke(settings.reinforcedFrame() ? 1.6f : 1.1f));
      g.draw(
          new RoundRectangle2D.Float(
              hole.x() - outer - (settings.reinforcedFrame() ? 2.2f : 0f),
              hole.y() - outer - (settings.reinforcedFrame() ? 2.2f : 0f),
              hole.width() + (outer + (settings.reinforcedFrame() ? 2.2f : 0f)) * 2f,
              hole.height() + (outer + (settings.reinforcedFrame() ? 2.2f : 0f)) * 2f,
              (radius + outer + (settings.reinforcedFrame() ? 2.2f : 0f)) * 2f,
              (radius + outer + (settings.reinforcedFrame() ? 2.2f : 0f)) * 2f));
      if (settings.reinforcedFrame()) {
        g.setColor(withAlpha(TradingWorkstationPaletteV1.ARMOR_HIGHLIGHT, 0.44f * rimStrength));
        g.setStroke(new BasicStroke(1f));
        g.draw(
            new RoundRectangle2D.Float(
                hole.x() + 6.2f,
                hole.y() + 6.2f,
                Math.max(1f, hole.width() - 12.4f),
                Math.max(1f, hole.height() - 12.4f),
                Math.max(1f, radius - 6.2f) * 2f,
                Math.max(1f, radius - 6.2f) * 2f));
      }
      paintRivets(g, hole, radius, band);
    } finally {
      g.dispose();
    }
  }

  private static void paintRivets(Graphics2D g, UiRect hole, float radius, float band) {
    float diag = (radius + band * 0.5f) * 0.70710678f;
    float[][] centers = {
      {hole.x() + radius - diag, hole.y() + radius - diag},
      {hole.right() - radius + diag, hole.y() + radius - diag},
      {hole.x() + radius - diag, hole.bottom() - radius + diag},
      {hole.right() - radius + diag, hole.bottom() - radius + diag}
    };
    for (float[] center : centers) {
      g.setColor(
          new Color(
              TradingWorkstationPaletteV1.mixRgb(
                  TradingWorkstationPaletteV1.ARMOR_RIM,
                  TradingWorkstationPaletteV1.ARMOR_HIGHLIGHT,
                  0.24f)));
      g.fill(new Ellipse2D.Float(center[0] - 2.2f, center[1] - 2.2f, 4.4f, 4.4f));
      g.setColor(new Color(TradingWorkstationPaletteV1.FLOW_CORE));
      g.fill(new Ellipse2D.Float(center[0] - 1.4f, center[1] - 1.4f, 2.8f, 2.8f));
    }
  }

  private static void paintObservationAids(
      Graphics2D graphics,
      UiRect hole,
      float radius,
      PortholeVisualSettingsV1 settings,
      long animationTimeNanos) {
    if (hole.width() < 440f
        || hole.height() < 260f
        || (!settings.crosshairEnabled() && !settings.bearingTicksEnabled())) {
      return;
    }
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      float glow = Math.max(0.35f, Math.min(1.65f, settings.frameGlowMultiplier()));
      if (settings.crosshairEnabled()) {
        float pulse =
            0.50f + 0.10f * (float) Math.sin(animationTimeNanos * (Math.PI * 2d / 5_600_000_000d));
        g.setColor(withAlpha(TradingWorkstationPaletteV1.FLOW_CORE, glow * pulse));
        g.setStroke(new BasicStroke(1.1f));
        float cx = hole.x() + hole.width() * 0.5f;
        float cy = hole.y() + hole.height() * 0.5f;
        g.drawLine(Math.round(cx - 28f), Math.round(cy), Math.round(cx - 8f), Math.round(cy));
        g.drawLine(Math.round(cx + 8f), Math.round(cy), Math.round(cx + 28f), Math.round(cy));
        g.drawLine(Math.round(cx), Math.round(cy - 28f), Math.round(cx), Math.round(cy - 8f));
        g.drawLine(Math.round(cx), Math.round(cy + 8f), Math.round(cx), Math.round(cy + 28f));
      }
      if (settings.bearingTicksEnabled()) {
        g.setColor(withAlpha(TradingWorkstationPaletteV1.INFO, glow * 0.62f));
        g.setStroke(new BasicStroke(1.1f));
        float left = hole.x() + radius + 16f;
        float right = hole.right() - radius - 16f;
        float top = hole.y() + 14f;
        float bottom = hole.bottom() - 14f;
        int horizontalTicks = 12;
        for (int index = 0; index <= horizontalTicks; index++) {
          float x = left + (right - left) * index / horizontalTicks;
          float length = index == horizontalTicks / 2 ? 9f : 6f;
          g.drawLine(Math.round(x), Math.round(top), Math.round(x), Math.round(top + length));
          g.drawLine(Math.round(x), Math.round(bottom - length), Math.round(x), Math.round(bottom));
        }
        float upper = hole.y() + radius + 16f;
        float lower = hole.bottom() - radius - 16f;
        float leftEdge = hole.x() + 14f;
        float rightEdge = hole.right() - 14f;
        int verticalTicks = 8;
        for (int index = 0; index <= verticalTicks; index++) {
          float y = upper + (lower - upper) * index / verticalTicks;
          float length = index == verticalTicks / 2 ? 9f : 6f;
          g.drawLine(
              Math.round(leftEdge), Math.round(y), Math.round(leftEdge + length), Math.round(y));
          g.drawLine(
              Math.round(rightEdge - length), Math.round(y), Math.round(rightEdge), Math.round(y));
        }
      }
    } finally {
      g.dispose();
    }
  }

  private static Color withAlpha(int rgb, float alpha) {
    return new Color(
        (rgb >> 16) & 0xff,
        (rgb >> 8) & 0xff,
        rgb & 0xff,
        Math.max(0, Math.min(255, Math.round(alpha * 255f))));
  }
}
