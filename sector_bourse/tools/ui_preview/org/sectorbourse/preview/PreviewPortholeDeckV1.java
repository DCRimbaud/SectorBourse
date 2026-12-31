/*
 * 职责：用生产 PortholeDeckViewV1 渲染观景台预览，并为透明大舷窗提供离线星空环境适配。
 * 数据流：确定性面板内容 → 生产 retained 页面树 → 测量出的开口；离线层只负责在开口内绘制模拟星空与共享玻璃效果。
 * 不变量：右侧控制卡、状态条和控件全部来自生产视图；模拟背景只填在开口内，不覆盖面板和命中区域。
 * 边界：不读取游戏、存档或实时星图；它是离线截图的明确环境适配，不冒充实机 Campaign 背景。
 * 失败语义：非法尺寸或透视内容由生产视图拒绝；预览不吞掉异常生成伪通过图。
 */
package org.sectorbourse.preview;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.geom.Arc2D;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.util.Arrays;
import java.util.Random;
import org.sectorbourse.adapters.starsector.ui.framework.PortholeDeckContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.PortholeDeckViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.PortholeVisualSettingsV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;

/** 观景台页面的离线预览入口。 */
final class PreviewPortholeDeckV1 {
  private static final long STAR_SEED = 0x5A17D00DL;

  private PreviewPortholeDeckV1() {}

  static void draw(
      Graphics2D graphics, TradingWorkstationLayoutV1.Bounds bounds, long animationTimeNanos) {
    int width = Math.max(1, Math.round(bounds.width()));
    int height = Math.max(1, Math.round(bounds.height()));
    PortholeDeckContentV1 content = previewContent();
    PortholeDeckViewV1 view = new PortholeDeckViewV1(width, height, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    Graphics2D clipped = (Graphics2D) graphics.create();
    try {
      clipped.translate(Math.round(bounds.x()), Math.round(bounds.y()));
      clipped.clipRect(0, 0, width, height);
      Java2DUiRenderContext context = new Java2DUiRenderContext(clipped, animationTimeNanos);
      root.layout(UiRect.viewport(width, height), context);
      root.paint(context);
      UiRect opening = view.portholeBounds();
      if (opening.isPositive()) {
        paintSpaceAndGlass(clipped, opening, animationTimeNanos, content.visualSettings());
      }
    } finally {
      clipped.dispose();
    }
  }

  private static PortholeDeckContentV1 previewContent() {
    PortholeVisualSettingsV1 settings = PortholeVisualSettingsV1.defaults();
    String selected = PreviewCopyV1.t("选中");
    String preset = PreviewCopyV1.t("预设");
    return new PortholeDeckContentV1(
        settings,
        PreviewCopyV1.t("观景控制"),
        PreviewCopyV1.t("舷窗模式"),
        Arrays.asList(
            new PortholeDeckContentV1.SliderV1(
                "glass-reflection",
                PreviewCopyV1.t("玻璃反光"),
                settings.glassReflectionPercent(),
                (value, committed) -> {}),
            new PortholeDeckContentV1.SliderV1(
                "flow-speed",
                PreviewCopyV1.t("流光速度"),
                settings.flowSpeedPercent(),
                (value, committed) -> {})),
        Arrays.asList(
            new PortholeDeckContentV1.ToggleV1(
                "dynamic-light", PreviewCopyV1.t("动态光影"), settings.dynamicLight(), () -> {}),
            new PortholeDeckContentV1.ToggleV1(
                "frame-highlight", PreviewCopyV1.t("窗框高光"), settings.frameHighlight(), () -> {})),
        PreviewCopyV1.t("环境"),
        Arrays.asList(
            new PortholeDeckContentV1.InfoRowV1(PreviewCopyV1.t("星系"), PreviewCopyV1.t("玛雅苏拉")),
            new PortholeDeckContentV1.InfoRowV1(PreviewCopyV1.t("停泊点"), PreviewCopyV1.t("深锚站")),
            new PortholeDeckContentV1.InfoRowV1(
                PreviewCopyV1.t("市场状态"), PreviewCopyV1.t("本地市场正常交易")),
            new PortholeDeckContentV1.InfoRowV1(PreviewCopyV1.t("环境光"), PreviewCopyV1.t("冷白"))),
        PreviewCopyV1.t("玻璃色调"),
        Arrays.asList(
            new PortholeDeckContentV1.TintV1(
                "cool_white",
                PreviewCopyV1.t("冷白"),
                selected,
                preset,
                PortholeVisualSettingsV1.GlassTintV1.COOL_WHITE.rgb(),
                true,
                () -> {}),
            new PortholeDeckContentV1.TintV1(
                "warm_gold",
                PreviewCopyV1.t("暖金"),
                selected,
                preset,
                PortholeVisualSettingsV1.GlassTintV1.WARM_GOLD.rgb(),
                false,
                () -> {}),
            new PortholeDeckContentV1.TintV1(
                "indigo",
                PreviewCopyV1.t("靛蓝"),
                selected,
                preset,
                PortholeVisualSettingsV1.GlassTintV1.INDIGO.rgb(),
                false,
                () -> {})),
        Arrays.asList(
            new PortholeDeckContentV1.StatusItemV1(
                PreviewCopyV1.t("当前星系"), PreviewCopyV1.t("玛雅苏拉")),
            new PortholeDeckContentV1.StatusItemV1(PreviewCopyV1.t("本地市场"), PreviewCopyV1.t("深锚站")),
            new PortholeDeckContentV1.StatusItemV1(PreviewCopyV1.t("游戏时间"), "206-03-26 12:21")),
        PreviewCopyV1.t("返回交易终端"),
        () -> {});
  }

  private static void paintSpaceAndGlass(
      Graphics2D graphics,
      UiRect hole,
      long animationTimeNanos,
      PortholeVisualSettingsV1 settings) {
    float radius = TradingWorkstationPortholeV1.openingRadius(hole.width(), hole.height());
    RoundRectangle2D.Float opening =
        new RoundRectangle2D.Float(
            hole.x(), hole.y(), hole.width(), hole.height(), radius * 2f, radius * 2f);
    paintSpaceBackdrop(graphics, hole, opening);
    long effectiveTime = settings.effectiveAnimationTimeNanos(animationTimeNanos);
    paintGlassInsideOpening(graphics, hole, opening, radius, effectiveTime, settings);
    paintMetalFrame(graphics, hole, opening, radius, settings);
  }

  /** 离线星空环境：只存在于预览开口内，用来代表实机透出的 Campaign 星图。 */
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

      // 斜向星云与冷暖光带，保持低对比度，避免遮住真实观察内容。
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

      g.setPaint(
          new GradientPaint(
              hole.x() + hole.width() * 0.48f,
              hole.y() + hole.height() * 0.92f,
              new Color(58, 116, 169, 28),
              hole.x() + hole.width() * 0.68f,
              hole.y() + hole.height() * 0.18f,
              new Color(12, 30, 55, 0)));
      Path2D.Float beam = new Path2D.Float();
      beam.moveTo(hole.x() + hole.width() * 0.38f, hole.bottom());
      beam.lineTo(hole.x() + hole.width() * 0.54f, hole.bottom());
      beam.lineTo(hole.x() + hole.width() * 0.86f, hole.y());
      beam.lineTo(hole.x() + hole.width() * 0.69f, hole.y());
      beam.closePath();
      g.fill(beam);

      // 确定性星点：同一场景每次渲染位置稳定，不依赖真实时间或随机种子。
      int areaBucket = Math.max(1, Math.round(hole.width() * hole.height() / 9000f));
      int stars = Math.max(45, Math.min(150, areaBucket));
      Random random = new Random(STAR_SEED);
      for (int index = 0; index < stars; index++) {
        float x = hole.x() + random.nextFloat() * hole.width();
        float y = hole.y() + random.nextFloat() * hole.height();
        float size = 0.7f + random.nextFloat() * 1.5f;
        int alpha = 46 + random.nextInt(128);
        g.setColor(new Color(194 + random.nextInt(50), 216 + random.nextInt(34), 246, alpha));
        g.fill(new Ellipse2D.Float(x, y, size, size));
      }

      // 远方行星与细光环。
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

      // 上方轨道弧线与观察准星，用来强调“正在透过舷窗观察而非静态壁纸”。
      g.setStroke(new BasicStroke(3.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      g.setColor(new Color(167, 216, 238, 82));
      g.draw(
          new Arc2D.Float(
              hole.x() - hole.width() * 0.16f,
              hole.y() - hole.height() * 0.28f,
              hole.width() * 0.72f,
              hole.height() * 1.10f,
              18f,
              88f,
              Arc2D.OPEN));
      g.setStroke(new BasicStroke(1f));
      g.setColor(new Color(208, 232, 246, 76));
      float crossX = hole.x() + hole.width() * 0.245f;
      float crossY = hole.y() + hole.height() * 0.535f;
      g.drawLine(
          Math.round(crossX - 34f),
          Math.round(crossY),
          Math.round(crossX + 34f),
          Math.round(crossY));
      g.drawLine(
          Math.round(crossX),
          Math.round(crossY - 34f),
          Math.round(crossX),
          Math.round(crossY + 34f));
      g.setColor(new Color(255, 192, 116, 190));
      g.fill(new Ellipse2D.Float(crossX - 2f, crossY - 2f, 4f, 4f));
    } finally {
      g.dispose();
    }
  }

  private static void paintGlassInsideOpening(
      Graphics2D graphics,
      UiRect hole,
      RoundRectangle2D opening,
      float radius,
      long effectiveTimeNanos,
      PortholeVisualSettingsV1 settings) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.clip(opening);
      float tintAlpha =
          TradingWorkstationPortholeV1.glassTintAlpha(effectiveTimeNanos)
              * settings.tintAlphaMultiplier();
      if (tintAlpha > 0f) {
        Color tint = new Color(settings.glassTint().rgb() & 0xFFFFFF);
        g.setColor(new Color(tint.getRed(), tint.getGreen(), tint.getBlue(), alphaByte(tintAlpha)));
        g.fill(opening);
      }
      float whiteAlpha =
          (TradingWorkstationPortholeV1.glassWhiteAlpha(effectiveTimeNanos)
                  + TradingWorkstationPortholeV1.glassSheenAlpha(effectiveTimeNanos))
              * settings.whiteAlphaMultiplier();
      if (whiteAlpha > 0f) {
        g.setColor(new Color(255, 255, 255, alphaByte(whiteAlpha)));
        g.fill(opening);
      }
      float[] bands = new float[TradingWorkstationPortholeV1.GLASS_REFLECTION_FLOAT_COUNT];
      int count =
          TradingWorkstationPortholeV1.writeGlassReflectionBands(
              hole.x(), hole.y(), hole.width(), hole.height(), effectiveTimeNanos, bands);
      float reflection = settings.reflectionMultiplier();
      for (int index = 0; index < count && reflection > 0f; index++) {
        int offset = index * TradingWorkstationPortholeV1.GLASS_REFLECTION_STRIDE;
        Color base =
            new Color(
                index == 0
                    ? TradingWorkstationPaletteV1.FLOW_LIGHT
                    : TradingWorkstationPaletteV1.FLOW_CORE);
        float alpha = Math.min(1f, bands[offset + 5] * reflection);
        g.setColor(new Color(base.getRed(), base.getGreen(), base.getBlue(), alphaByte(alpha)));
        g.setStroke(
            new BasicStroke(
                Math.max(1f, bands[offset + 4]), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
        g.drawLine(
            Math.round(bands[offset]),
            Math.round(bands[offset + 1]),
            Math.round(bands[offset + 2]),
            Math.round(bands[offset + 3]));
      }
      if (settings.glassRimEnabled()) {
        float inset = 4f;
        g.setColor(
            withAlpha(
                TradingWorkstationPaletteV1.FLOW_CORE,
                TradingWorkstationPortholeV1.glassRimAlpha(effectiveTimeNanos)));
        g.setStroke(new BasicStroke(1.3f));
        g.draw(
            new RoundRectangle2D.Float(
                hole.x() + inset,
                hole.y() + inset,
                Math.max(1f, hole.width() - inset * 2f),
                Math.max(1f, hole.height() - inset * 2f),
                Math.max(1f, radius - inset) * 2f,
                Math.max(1f, radius - inset) * 2f));
      }
    } finally {
      g.dispose();
    }
  }

  private static void paintMetalFrame(
      Graphics2D graphics,
      UiRect hole,
      RoundRectangle2D opening,
      float radius,
      PortholeVisualSettingsV1 settings) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      float band = TradingWorkstationPortholeV1.FRAME_BAND;
      float outerRadius = radius + band;
      RoundRectangle2D.Float outer =
          new RoundRectangle2D.Float(
              hole.x() - band,
              hole.y() - band,
              hole.width() + band * 2f,
              hole.height() + band * 2f,
              outerRadius * 2f,
              outerRadius * 2f);
      Area ring = new Area(outer);
      ring.subtract(new Area(opening));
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

      float outerOffset = TradingWorkstationPortholeV1.FRAME_OUTER_OFFSET;
      g.setStroke(new BasicStroke(1f));
      g.setColor(
          new Color(
              TradingWorkstationPaletteV1.mixRgb(
                  TradingWorkstationPaletteV1.EDGE,
                  TradingWorkstationPaletteV1.SHELL_CHASSIS,
                  0.34f)));
      g.draw(
          new RoundRectangle2D.Float(
              hole.x() - outerOffset,
              hole.y() - outerOffset,
              hole.width() + outerOffset * 2f,
              hole.height() + outerOffset * 2f,
              (radius + outerOffset) * 2f,
              (radius + outerOffset) * 2f));
      g.setColor(new Color(TradingWorkstationPaletteV1.SHELL_CHASSIS));
      g.setStroke(new BasicStroke(1.8f));
      g.draw(
          new RoundRectangle2D.Float(
              hole.x() - 0.4f,
              hole.y() - 0.4f,
              hole.width() + 0.8f,
              hole.height() + 0.8f,
              radius * 2f,
              radius * 2f));
      if (settings.glassRimEnabled()) {
        float inset = TradingWorkstationPortholeV1.FRAME_HIGHLIGHT_INSET;
        g.setColor(withAlpha(TradingWorkstationPaletteV1.FLOW_CORE, 150f / 255f));
        g.setStroke(new BasicStroke(1f));
        g.draw(
            new RoundRectangle2D.Float(
                hole.x() + inset,
                hole.y() + inset,
                Math.max(1f, hole.width() - inset * 2f),
                Math.max(1f, hole.height() - inset * 2f),
                Math.max(1f, radius - inset) * 2f,
                Math.max(1f, radius - inset) * 2f));
      }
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
    } finally {
      g.dispose();
    }
  }

  private static Color withAlpha(int rgb, float alpha) {
    return new Color((rgb >> 16) & 0xff, (rgb >> 8) & 0xff, rgb & 0xff, alphaByte(alpha));
  }

  private static int alphaByte(float alpha) {
    return Math.max(0, Math.min(255, Math.round(alpha * 255f)));
  }
}
