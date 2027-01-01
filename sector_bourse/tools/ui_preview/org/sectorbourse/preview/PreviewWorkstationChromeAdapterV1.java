/*
 * 职责：把生产工作台的固定壳体几何、面板色阶与金属装甲令牌适配到 Java2D 离屏后端。
 * 数据流：生产 TradingWorkstationLayoutV1/Palette/Chrome 常量 → Java2D 壳体与面板像素。
 * 不变量：本类只绘制页面外框、背景面板和命令栏装甲；文字、按钮、卡片内容、表格、日历、图表、
 *         滚动条、弹窗和输入全部由生产 retained View 通过 Java2DUiRenderContext 绘制。
 * 边界：实机对应 OpenGL 壳体后端；Java2D 适配不读取业务状态、不创建 retained 控件、不参与命中。
 * 失败语义：非正尺寸直接忽略，避免除零或为不可见区域生成退化形状。
 */
package org.sectorbourse.preview;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** Java2D 预览唯一允许直绘的工作台壳体后端；禁止在此加入任何业务组件绘制。 */
final class PreviewWorkstationChromeAdapterV1 {
  static final Color CARD = new Color(TradingWorkstationPaletteV1.PANEL, true);
  static final Color CARD_ALT = new Color(TradingWorkstationPaletteV1.PANEL_ALTERNATE, true);
  static final Color CHART = new Color(TradingWorkstationPaletteV1.CHART, true);
  static final Color LINE = new Color(TradingWorkstationPaletteV1.EDGE, true);

  private static final Color CHASSIS_DARK =
      new Color(TradingWorkstationPaletteV1.SHELL_CHASSIS, true);
  private static final Color CHASSIS_EDGE =
      new Color(TradingWorkstationPaletteV1.SHELL_STRUCTURE_EDGE, true);
  private static final Color ARMOR_RIM = new Color(TradingWorkstationPaletteV1.ARMOR_RIM, true);
  private static final Color ARMOR_INNER_LINE =
      new Color(TradingWorkstationPaletteV1.ARMOR_LIGHT, true);
  private static final Color ARMOR_HALO_OUTER =
      new Color(TradingWorkstationPaletteV1.ARMOR_LIGHT_HALO_OUTER, true);
  private static final Color ARMOR_HALO_INNER =
      new Color(TradingWorkstationPaletteV1.ARMOR_LIGHT_HALO_INNER, true);
  private static final Color ARMOR_HIGHLIGHT =
      new Color(TradingWorkstationPaletteV1.ARMOR_HIGHLIGHT, true);
  private static final Color ARMOR_SHADE = new Color(TradingWorkstationPaletteV1.ARMOR_SHADE, true);
  private static final Color ACCENT = new Color(TradingWorkstationPaletteV1.ACCENT, true);
  private static final Color INFO = new Color(TradingWorkstationPaletteV1.INFO, true);
  private static final Color WARM = new Color(TradingWorkstationPaletteV1.WARNING, true);
  private static final Color EDGE = new Color(TradingWorkstationPaletteV1.EDGE, true);
  private static final ThreadLocal<float[]> ARMOR_VERTICES =
      ThreadLocal.withInitial(
          () -> new float[TradingWorkstationChromeV1.ARMOR_POLYGON_FLOAT_COUNT]);
  private static final ThreadLocal<float[]> ARMOR_BEVEL_SEGMENTS =
      ThreadLocal.withInitial(() -> new float[TradingWorkstationChromeV1.ARMOR_BEVEL_FLOAT_COUNT]);

  private PreviewWorkstationChromeAdapterV1() {}

  /** 绘制实心深石墨底壳；只有命令栏与最外沿用复合装甲和冷光描边。 */
  static void fillWindowBackground(Graphics2D graphics, TradingWorkstationLayoutV1 layout) {
    float width = Math.max(1f, layout.header().width());
    float height = Math.max(1f, layout.windowHeight());
    Graphics2D shell = (Graphics2D) graphics.create();
    try {
      Path2D.Float chassis =
          armorShape(
              0.5f,
              0.5f,
              width - 1f,
              height - 1f,
              TradingWorkstationChromeV1.SHELL_LARGE_CUT,
              TradingWorkstationChromeV1.SHELL_SMALL_CUT,
              TradingWorkstationChromeV1.SHELL_LARGE_CUT,
              TradingWorkstationChromeV1.SHELL_SMALL_CUT);
      shell.setColor(CHASSIS_DARK);
      shell.fill(chassis);
      // 与运行时 drawWorkstationChassis 一致：只在外沿叠光晕和亮线，不向内部面板穿线。
      shell.setColor(new Color(TradingWorkstationPaletteV1.SHELL_EDGE_GLOW, true));
      shell.setStroke(new BasicStroke(4f));
      shell.draw(chassis);
      shell.setColor(new Color(TradingWorkstationPaletteV1.SHELL_EDGE_LIGHT, true));
      shell.setStroke(new BasicStroke(1.25f));
      shell.draw(chassis);
    } finally {
      shell.dispose();
    }
  }

  /**
   * 绘制与运行时同形的一级面板装甲。
   *
   * <p>外圈和亮带保持共线断开，暗槽覆盖到原倒角线，再由接法向内收的最终面层露出暗槽， 因而浅色装饰边不会连成斜杠，深色内线也能连续绕角。
   */
  static void panel(Graphics2D graphics, float x, float y, float width, float height, Color fill) {
    if (width <= 0f || height <= 0f) {
      return;
    }
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      float large =
          TradingWorkstationChromeV1.panelLargeCut(
              width, height, TradingWorkstationChromeV1.PANEL_RADIUS);
      if (large <= 0.5f) {
        float radius = Math.min(18f, Math.min(width, height) * 0.28f);
        RoundRectangle2D.Float face =
            new RoundRectangle2D.Float(x, y, width, height, radius * 2f, radius * 2f);
        g.setColor(fill);
        g.fill(face);
        g.setColor(LINE);
        g.setStroke(new BasicStroke(1f));
        g.draw(face);
        return;
      }
      float small = TradingWorkstationChromeV1.panelSmallCut(large, 0f);
      boolean dark = UiTheme.defaults().colors().isDarkMode();
      Color lipColor = dark ? ARMOR_INNER_LINE : ARMOR_HIGHLIGHT;
      g.setColor(ACCENT);
      g.fill(armorShape(x, y, width, height, large, small, large, small));
      float outerBand = TradingWorkstationChromeV1.PANEL_ARMOR_OUTER_BAND;
      float highlightLarge =
          TradingWorkstationChromeV1.insetArmorRingCut(large, outerBand, outerBand);
      float highlightSmall =
          TradingWorkstationChromeV1.insetArmorRingCut(small, outerBand, outerBand);
      g.setColor(
          withAlpha(
              lipColor,
              dark
                  ? TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_ALPHA_DARK
                  : TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_ALPHA_LIGHT));
      g.fill(
          armorShape(
              x + outerBand,
              y + outerBand,
              Math.max(1f, width - outerBand * 2f),
              Math.max(1f, height - outerBand * 2f),
              highlightLarge,
              highlightSmall,
              highlightLarge,
              highlightSmall));
      float highlightBand = TradingWorkstationChromeV1.PANEL_ARMOR_HIGHLIGHT_BAND;
      float channelInset = outerBand + highlightBand;
      float channelLarge =
          TradingWorkstationChromeV1.insetArmorRingCut(
              highlightLarge, highlightBand, highlightBand);
      float channelSmall =
          TradingWorkstationChromeV1.insetArmorRingCut(
              highlightSmall, highlightBand, highlightBand);
      g.setColor(withAlpha(ARMOR_SHADE, TradingWorkstationChromeV1.PANEL_ARMOR_CHANNEL_ALPHA));
      g.fill(
          armorShape(
              x + channelInset,
              y + channelInset,
              Math.max(1f, width - channelInset * 2f),
              Math.max(1f, height - channelInset * 2f),
              channelLarge,
              channelSmall,
              channelLarge,
              channelSmall));
      float faceInset = TradingWorkstationChromeV1.PANEL_ARMOR_TOTAL_BAND;
      float channelBand = TradingWorkstationChromeV1.PANEL_ARMOR_CHANNEL_BAND;
      float faceLarge =
          TradingWorkstationChromeV1.insetArmorFaceCut(channelLarge, channelBand, channelBand);
      float faceSmall =
          TradingWorkstationChromeV1.insetArmorFaceCut(channelSmall, channelBand, channelBand);
      g.setColor(fill);
      g.fill(
          armorShape(
              x + faceInset,
              y + faceInset,
              Math.max(1f, width - faceInset * 2f),
              Math.max(1f, height - faceInset * 2f),
              faceLarge,
              faceSmall,
              faceLarge,
              faceSmall));
    } finally {
      g.dispose();
    }
  }

  /** 命令栏复合装甲：阴影、外框、内嵌面与迎光边均复用生产切角和色阶。 */
  static void armorPanel(
      Graphics2D graphics, float x, float y, float width, float height, Color fill) {
    if (width <= 0f || height <= 0f) {
      return;
    }
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      float shortSide = Math.min(width, height);
      float largeCut =
          clamp(
              Math.min(TradingWorkstationChromeV1.HEADER_ARMOR_LARGE_CUT, shortSide * 0.11f),
              3f,
              TradingWorkstationChromeV1.HEADER_ARMOR_LARGE_CUT);
      float smallCut =
          clamp(
              Math.min(TradingWorkstationChromeV1.HEADER_ARMOR_SMALL_CUT, shortSide * 0.035f),
              1f,
              TradingWorkstationChromeV1.HEADER_ARMOR_SMALL_CUT);
      Path2D.Float shadow =
          armorShape(x + 1.2f, y + 2.4f, width, height, smallCut, largeCut, smallCut, largeCut);
      g.setColor(withAlpha(CHASSIS_DARK, TradingWorkstationChromeV1.HEADER_ARMOR_SHADOW_ALPHA));
      g.fill(shadow);
      Path2D.Float chassis =
          armorShape(x, y, width, height, largeCut, smallCut, largeCut, smallCut);
      g.setColor(ARMOR_RIM);
      g.fill(chassis);
      g.setColor(withAlpha(CHASSIS_EDGE, TradingWorkstationChromeV1.HEADER_ARMOR_OUTER_EDGE_ALPHA));
      g.setStroke(new BasicStroke(1.2f));
      g.draw(chassis);
      float inset = 2.4f;
      Path2D.Float face =
          armorShape(
              x + inset,
              y + inset,
              Math.max(1f, width - inset * 2f),
              Math.max(1f, height - inset * 2f),
              Math.max(1f, largeCut - 1f),
              Math.max(0.8f, smallCut - 0.6f),
              Math.max(1f, largeCut - 1f),
              Math.max(0.8f, smallCut - 0.6f));
      g.setColor(fill);
      g.fill(face);
      g.setColor(withAlpha(LINE, TradingWorkstationChromeV1.HEADER_ARMOR_FACE_EDGE_ALPHA));
      g.setStroke(new BasicStroke(1f));
      g.draw(face);
      drawArmorBevel(g, x, y, width, height, largeCut, smallCut);
    } finally {
      g.dispose();
    }
  }

  /** 只在图表区域的可交互样例上画生产 hover 高光，不承载文字或控件。 */
  static void drawHoverAccents(Graphics2D graphics, TradingWorkstationLayoutV1.Bounds bounds) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setStroke(new BasicStroke(1.25f));
      for (TradingWorkstationChromeV1.SegmentV1 segment :
          TradingWorkstationChromeV1.hoverAccentSegments(bounds)) {
        Color color = chromeToneColor(segment.tone());
        g.setColor(withAlpha(color, segment.alpha()));
        g.drawLine(
            Math.round(segment.x1()),
            Math.round(segment.y1()),
            Math.round(segment.x2()),
            Math.round(segment.y2()));
      }
    } finally {
      g.dispose();
    }
  }

  private static void drawArmorBevel(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      float largeCut,
      float smallCut) {
    float[] segments = ARMOR_BEVEL_SEGMENTS.get();
    int count =
        TradingWorkstationChromeV1.writeArmorBevel(
            segments, x, y, width, height, largeCut, smallCut);
    for (int segment = 0; segment < count; segment++) {
      int offset = segment * TradingWorkstationChromeV1.ARMOR_BEVEL_STRIDE;
      int layer = Math.round(segments[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_LAYER]);
      graphics.setColor(
          withAlpha(
              armorBevelColor(layer),
              segments[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_ALPHA]));
      graphics.setStroke(
          new BasicStroke(segments[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_WIDTH]));
      graphics.drawLine(
          Math.round(segments[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_X1]),
          Math.round(segments[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_Y1]),
          Math.round(segments[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_X2]),
          Math.round(segments[offset + TradingWorkstationChromeV1.ARMOR_BEVEL_Y2]));
    }
  }

  /** 把共享倒角层序号映射到离线 AWT 颜色；与实机保持同一调色板 token。 */
  private static Color armorBevelColor(int layer) {
    switch (layer) {
      case 0:
        return ARMOR_HALO_OUTER;
      case 1:
        return ARMOR_HALO_INNER;
      case 2:
        return ARMOR_INNER_LINE;
      case 3:
        return ARMOR_HIGHLIGHT;
      case 4:
        return ARMOR_SHADE;
      default:
        return LINE;
    }
  }

  private static Path2D.Float armorShape(
      float x,
      float y,
      float width,
      float height,
      float topLeft,
      float topRight,
      float bottomRight,
      float bottomLeft) {
    float[] vertices = ARMOR_VERTICES.get();
    if (!TradingWorkstationChromeV1.writeArmorPolygon(
        vertices, x, y, width, height, topLeft, topRight, bottomRight, bottomLeft)) {
      return new Path2D.Float();
    }
    Path2D.Float shape = new Path2D.Float();
    shape.moveTo(vertices[0], vertices[1]);
    for (int index = 2; index < TradingWorkstationChromeV1.ARMOR_POLYGON_FLOAT_COUNT; index += 2) {
      shape.lineTo(vertices[index], vertices[index + 1]);
    }
    shape.closePath();
    return shape;
  }

  private static Color chromeToneColor(TradingWorkstationChromeV1.Tone tone) {
    switch (tone) {
      case ACCENT:
        return ACCENT;
      case INFO:
        return INFO;
      case WARM:
        return WARM;
      case EDGE:
      default:
        return EDGE;
    }
  }

  private static Color withAlpha(Color color, float alpha) {
    return new Color(
        color.getRed(),
        color.getGreen(),
        color.getBlue(),
        Math.max(0, Math.min(255, Math.round(alpha * 255f))));
  }

  private static float clamp(float value, float minimum, float maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }
}
