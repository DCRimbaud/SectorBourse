/*
 * 职责：为“组件化重做”示意提供共享的 Java2D 面板、文字、标签、进度条和迷你图表绘制原语。
 * 输入/输出：逻辑坐标和固定示意数据输出 PNG 像素；只服务于预览，不读取业务状态。
 * 边界：不实现正式 UI，不替代 retained 组件和游戏内 GL/字体/输入验收。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.preview;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.sectorbourse.adapters.starsector.ui.framework.UiSemanticToneV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 仅在离线预览中使用的高密度浅色组件绘制原语。 */
final class PreviewRedesignPrimitivesV1 {
  private static final Set<String> REPORTED_TRUNCATIONS = new HashSet<String>();

  // 不承载文字的外层遮罩使用当前面板色并保留少量透明度，让战术地图仍能透出；深色模式下不再发白。
  static final Color PAGE =
      new Color(
          TradingWorkstationPaletteV1.withAlpha(TradingWorkstationPaletteV1.PANEL, 0xe8), true);
  // 黑白模式共享同一层级规则：卡片、交替卡与嵌入槽都由当前激活色板派生。
  static final Color CARD = new Color(TradingWorkstationPaletteV1.PANEL, true);
  static final Color CARD_ALT = new Color(TradingWorkstationPaletteV1.PANEL_ALTERNATE, true);
  static final Color CARD_SOFT =
      new Color(
          TradingWorkstationPaletteV1.mixRgb(
              TradingWorkstationPaletteV1.PANEL_ALTERNATE,
              TradingWorkstationPaletteV1.ACCENT,
              0.14f),
          true);
  static final Color CARD_SELECTED = new Color(0xffffffff);
  static final Color CHASSIS_DARK = new Color(TradingWorkstationPaletteV1.SHELL_CHASSIS, true);
  static final Color CHASSIS_EDGE =
      new Color(TradingWorkstationPaletteV1.SHELL_STRUCTURE_EDGE, true);
  static final Color ARMOR_RIM = new Color(TradingWorkstationPaletteV1.ARMOR_RIM, true);
  static final Color ARMOR_INNER_LINE = new Color(TradingWorkstationPaletteV1.ARMOR_LIGHT, true);
  static final Color ARMOR_HIGHLIGHT = new Color(TradingWorkstationPaletteV1.ARMOR_HIGHLIGHT, true);
  static final Color ARMOR_SHADE = new Color(TradingWorkstationPaletteV1.ARMOR_SHADE, true);
  static final Color CARD_MINT = CARD;
  static final Color CARD_SAND = CARD;
  static final Color CARD_BLUE = CARD;
  static final Color CARD_LAVENDER = CARD;
  static final Color CARD_ROSE = CARD;
  static final Color LINE = new Color(TradingWorkstationPaletteV1.EDGE, true);
  static final Color LINE_SOFT =
      new Color(
          TradingWorkstationPaletteV1.mixRgb(
              TradingWorkstationPaletteV1.EDGE, TradingWorkstationPaletteV1.PANEL, 0.26f),
          true);
  static final Color GRID = new Color(TradingWorkstationPaletteV1.GRID, true);
  static final Color TEXT = new Color(TradingWorkstationPaletteV1.TEXT, true);
  static final Color MUTED = new Color(TradingWorkstationPaletteV1.MUTED_TEXT, true);
  static final Color SUBTLE =
      new Color(
          TradingWorkstationPaletteV1.mixRgb(
              TradingWorkstationPaletteV1.MUTED_TEXT, TradingWorkstationPaletteV1.PANEL, 0.18f),
          true);
  static final Color ACCENT = new Color(TradingWorkstationPaletteV1.ACCENT, true);
  static final Color ACCENT_SOFT =
      new Color(
          TradingWorkstationPaletteV1.mixRgb(
              TradingWorkstationPaletteV1.PANEL, TradingWorkstationPaletteV1.ACCENT, 0.20f),
          true);
  static final Color INFO = new Color(TradingWorkstationPaletteV1.INFO, true);
  // 固定红绿仅表示成功/危险等非行情状态；涨跌方向必须调用下方 positive/negative 主题方法。
  static final Color GREEN = new Color(TradingWorkstationPaletteV1.POSITIVE, true);
  static final Color GREEN_SOFT =
      new Color(
          TradingWorkstationPaletteV1.mixRgb(
              TradingWorkstationPaletteV1.PANEL, TradingWorkstationPaletteV1.POSITIVE, 0.18f),
          true);
  static final Color RED = new Color(TradingWorkstationPaletteV1.NEGATIVE, true);
  static final Color RED_SOFT =
      new Color(
          TradingWorkstationPaletteV1.mixRgb(
              TradingWorkstationPaletteV1.PANEL, TradingWorkstationPaletteV1.NEGATIVE, 0.18f),
          true);
  static final Color AMBER = new Color(TradingWorkstationPaletteV1.WARNING, true);
  static final Color AMBER_SOFT =
      new Color(
          TradingWorkstationPaletteV1.mixRgb(
              TradingWorkstationPaletteV1.PANEL, TradingWorkstationPaletteV1.WARNING, 0.18f),
          true);
  static final Color PURPLE = new Color(TradingWorkstationPaletteV1.CHART_MA20, true);
  static final Color TEAL = new Color(TradingWorkstationPaletteV1.INFO, true);
  static final Color CHIP_GREY =
      new Color(
          TradingWorkstationPaletteV1.mixRgb(
              TradingWorkstationPaletteV1.PANEL_ALTERNATE, TradingWorkstationPaletteV1.EDGE, 0.28f),
          true);

  private PreviewRedesignPrimitivesV1() {}

  /** 正向/上涨语义文本色；显式读取当前 UiTheme，跟随 LunaLib 约定而非界面语言。 */
  static Color positiveTone() {
    return new Color(UiTheme.defaults().colors().positive(), true);
  }

  /** 负向/下跌语义文本色；与 positiveTone 共用同一份已解析主题。 */
  static Color negativeTone() {
    return new Color(UiTheme.defaults().colors().negative(), true);
  }

  /** 正向/上涨实块色；三档量化由 UiTheme 统一提供，页面不得自造浅红浅绿。 */
  static Color positiveFill(float intensity, boolean pressed) {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    return new Color(colors.directionalFill(UiSemanticToneV1.POSITIVE, intensity, pressed), true);
  }

  /** 负向/下跌实块色；与 positiveFill 使用相同明度与对比度约束。 */
  static Color negativeFill(float intensity, boolean pressed) {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    return new Color(colors.directionalFill(UiSemanticToneV1.NEGATIVE, intensity, pressed), true);
  }

  /** 正向标签的浅色底；仅用于小徽标，不用于热力图/日历大色块。 */
  static Color positiveSoft() {
    return mix(CARD, positiveTone(), 0.13f);
  }

  /** 负向标签的浅色底；仅用于小徽标，不用于热力图/日历大色块。 */
  static Color negativeSoft() {
    return mix(CARD, negativeTone(), 0.13f);
  }

  static Font font(int size, boolean bold) {
    // 预览统一以 1080p 全屏可读性为准，禁止业务标签落到 12px 以下。
    int readableSize = Math.max(12, size);
    return new Font("Dialog", bold ? Font.BOLD : Font.PLAIN, readableSize);
  }

  static void enableQuality(Graphics2D graphics) {
    graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    graphics.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    graphics.setRenderingHint(
        RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
  }

  static void panel(
      Graphics2D graphics, float x, float y, float width, float height, Color fill, Color border) {
    if (width <= 0f || height <= 0f) {
      return;
    }
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      // 交易内容区优先用底色差和留白分区，不再给每块面板加硬投影与深框。
      // 圆角只承担控件触感，不把圆角继续放大成另一套“圆盒子”。
      float radius = Math.min(18f, Math.min(width, height) * 0.28f);
      RoundRectangle2D.Float face =
          new RoundRectangle2D.Float(x, y, width, height, radius * 2f, radius * 2f);
      paintSurface(g, face, fill);
      if (border != null) {
        g.setColor(mix(border, fill, 0.64f));
        g.setStroke(new BasicStroke(1f));
        g.draw(
            new RoundRectangle2D.Float(
                x + 0.55f,
                y + 0.55f,
                Math.max(1f, width - 1.1f),
                Math.max(1f, height - 1.1f),
                radius * 2f,
                radius * 2f));
      }
      int brightness = (fill.getRed() * 299 + fill.getGreen() * 587 + fill.getBlue() * 114) / 1000;
      if (brightness >= 155) {
        g.setColor(ARMOR_HIGHLIGHT);
        g.setStroke(new BasicStroke(1f));
        g.drawLine(
            Math.round(x + radius + 2f),
            Math.round(y + 1.2f),
            Math.round(x + width - radius - 2f),
            Math.round(y + 1.2f));
      }
    } finally {
      g.dispose();
    }
  }

  /**
   * 绘制白色轨道工作站的复合装甲命令栏。
   *
   * <p>功能切割只出现在少数组件端头：外框是冷白复合面与深海军蓝内衬， 迎光边用多层冰蓝描边模拟局部光源。每层都是少量实色线条，不做纹理、
   * 模糊后处理或逐帧分配；内部数据面板继续使用圆角而非重复切角。
   */
  static void armorPanel(
      Graphics2D graphics, float x, float y, float width, float height, Color fill, Color border) {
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
      g.setColor(CHASSIS_DARK);
      g.fill(shadow);
      Path2D.Float chassis =
          armorShape(x, y, width, height, largeCut, smallCut, largeCut, smallCut);
      g.setColor(ARMOR_RIM);
      g.fill(chassis);
      g.setColor(CHASSIS_EDGE);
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
      paintSurface(g, face, fill);
      g.setColor(border == null ? LINE_SOFT : mix(border, ACCENT, 0.20f));
      g.setStroke(new BasicStroke(1f));
      g.draw(face);
      drawArmorBevel(g, x, y, width, height, largeCut, smallCut);
    } finally {
      g.dispose();
    }
  }

  static void backdrop(Graphics2D graphics, float x, float y, float width, float height) {
    if (width <= 0f || height <= 0f) {
      return;
    }
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      RoundRectangle2D.Float shape = new RoundRectangle2D.Float(x, y, width, height, 20f, 20f);
      g.setColor(PAGE);
      g.fill(shape);
    } finally {
      g.dispose();
    }
  }

  static void panelSoft(
      Graphics2D graphics, float x, float y, float width, float height, Color fill, Color border) {
    if (width <= 0f || height <= 0f) {
      return;
    }
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      // 内部子卡片保持干净圆角和轻量描边，不用黑色底影制造旧式设备边框。
      float radius = Math.min(12f, Math.min(width, height) * 0.28f);
      RoundRectangle2D.Float shape =
          new RoundRectangle2D.Float(x, y, width, height, radius * 2f, radius * 2f);
      int brightness = (fill.getRed() * 299 + fill.getGreen() * 587 + fill.getBlue() * 114) / 1000;
      paintSurface(g, shape, fill);
      if (border != null) {
        g.setColor(mix(border, fill, 0.68f));
        g.setStroke(new BasicStroke(1f));
        g.draw(
            new RoundRectangle2D.Float(
                x + 0.55f,
                y + 0.55f,
                Math.max(1f, width - 1.1f),
                Math.max(1f, height - 1.1f),
                radius * 2f,
                radius * 2f));
      }
      if (brightness >= 150) {
        g.setColor(ARMOR_HIGHLIGHT);
        g.setStroke(new BasicStroke(1f));
        g.drawLine(
            Math.round(x + 2f),
            Math.round(y + 1.2f),
            Math.round(x + width - 2f),
            Math.round(y + 1.2f));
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
    float outerInset = 1.1f;
    float innerInset = 3.2f;
    // 冰蓝光源放在迎光上沿和左沿；三层低透明度实线形成克制光晕，不使用高斯模糊。
    float topX1 = x + largeCut + outerInset;
    float topX2 = x + width - smallCut - outerInset;
    float topY = y + outerInset;
    drawLightLine(graphics, topX1, topY, topX2, topY);
    float leftX = x + outerInset;
    float leftY1 = y + largeCut + outerInset;
    float leftY2 = y + height - smallCut - outerInset;
    drawLightLine(graphics, leftX, leftY1, leftX, leftY2);
    // 内面再由冷白高光和深灰暗线各压一条，形成一格真实厚度而不是白纸片。
    graphics.setColor(ARMOR_HIGHLIGHT);
    graphics.drawLine(
        Math.round(x + largeCut + innerInset),
        Math.round(y + innerInset),
        Math.round(x + width - smallCut - innerInset),
        Math.round(y + innerInset));
    graphics.setColor(ARMOR_SHADE);
    graphics.drawLine(
        Math.round(x + smallCut + innerInset),
        Math.round(y + height - innerInset),
        Math.round(x + width - largeCut - innerInset),
        Math.round(y + height - innerInset));
  }

  private static void drawLightLine(Graphics2D graphics, float x1, float y1, float x2, float y2) {
    Color[] colors = {
      new Color(TradingWorkstationPaletteV1.ARMOR_LIGHT_HALO_OUTER, true),
      new Color(TradingWorkstationPaletteV1.ARMOR_LIGHT_HALO_INNER, true),
      ARMOR_INNER_LINE
    };
    float[] widths = {4.5f, 2.2f, 1.1f};
    for (int index = 0; index < colors.length; index++) {
      graphics.setColor(colors[index]);
      graphics.setStroke(new BasicStroke(widths[index]));
      graphics.drawLine(Math.round(x1), Math.round(y1), Math.round(x2), Math.round(y2));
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
    float limit = Math.max(1f, Math.min(width, height) * 0.45f);
    float tl = clamp(topLeft, 0.8f, limit);
    float tr = clamp(topRight, 0.8f, limit);
    float br = clamp(bottomRight, 0.8f, limit);
    float bl = clamp(bottomLeft, 0.8f, limit);
    Path2D.Float shape = new Path2D.Float();
    shape.moveTo(x + tl, y);
    shape.lineTo(x + width - tr, y);
    shape.lineTo(x + width, y + tr);
    shape.lineTo(x + width, y + height - br);
    shape.lineTo(x + width - br, y + height);
    shape.lineTo(x + bl, y + height);
    shape.lineTo(x, y + height - bl);
    shape.lineTo(x, y + tl);
    shape.closePath();
    return shape;
  }

  private static float clamp(float value, float minimum, float maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }

  private static Color mix(Color first, Color second, float ratio) {
    float clamped = Math.max(0f, Math.min(1f, ratio));
    float inverse = 1f - clamped;
    return new Color(
        Math.round(first.getRed() * inverse + second.getRed() * clamped),
        Math.round(first.getGreen() * inverse + second.getGreen() * clamped),
        Math.round(first.getBlue() * inverse + second.getBlue() * clamped),
        first.getAlpha());
  }

  private static void paintSurface(Graphics2D graphics, Shape shape, Color fill) {
    graphics.setColor(fill);
    graphics.fill(shape);
  }

  static void text(
      Graphics2D graphics,
      String value,
      float x,
      float baseline,
      float maxWidth,
      Font font,
      Color color) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setFont(font);
      g.setColor(color);
      String fitted = fit(g, PreviewCopyV1.t(value), maxWidth);
      g.drawString(fitted, Math.round(x), Math.round(baseline));
    } finally {
      g.dispose();
    }
  }

  static void textRight(
      Graphics2D graphics,
      String value,
      float right,
      float baseline,
      float maxWidth,
      Font font,
      Color color) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setFont(font);
      g.setColor(color);
      String fitted = fit(g, PreviewCopyV1.t(value), maxWidth);
      int width = g.getFontMetrics().stringWidth(fitted);
      g.drawString(fitted, Math.round(right - width), Math.round(baseline));
    } finally {
      g.dispose();
    }
  }

  static void textCenter(
      Graphics2D graphics,
      String value,
      float centerX,
      float baseline,
      float maxWidth,
      Font font,
      Color color) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setFont(font);
      g.setColor(color);
      String fitted = fit(g, PreviewCopyV1.t(value), maxWidth);
      int width = g.getFontMetrics().stringWidth(fitted);
      g.drawString(fitted, Math.round(centerX - width * 0.5f), Math.round(baseline));
    } finally {
      g.dispose();
    }
  }

  static void textBox(
      Graphics2D graphics,
      String value,
      float x,
      float y,
      float width,
      float height,
      Font font,
      Color color,
      int alignment) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setFont(font);
      g.setColor(color);
      String fitted = fit(g, PreviewCopyV1.t(value), width);
      FontMetrics metrics = g.getFontMetrics();
      int textWidth = metrics.stringWidth(fitted);
      float tx = x;
      if (alignment == 1) {
        tx = x + Math.max(0f, (width - textWidth) * 0.5f);
      } else if (alignment == 2) {
        tx = x + Math.max(0f, width - textWidth);
      }
      float baseline = y + (height + metrics.getAscent() - metrics.getDescent()) * 0.5f;
      g.drawString(fitted, Math.round(tx), Math.round(baseline));
    } finally {
      g.dispose();
    }
  }

  static void chip(
      Graphics2D graphics,
      String label,
      float x,
      float y,
      float width,
      float height,
      Color fill,
      Color border,
      Color textColor,
      boolean bold) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(fill);
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 12f, 12f));
      if (border != null) {
        g.setColor(border);
        g.setStroke(new BasicStroke(1f));
        g.draw(
            new RoundRectangle2D.Float(
                x + 0.5f, y + 0.5f, Math.max(1f, width - 1f), Math.max(1f, height - 1f), 12f, 12f));
      }
      textBox(
          g,
          label,
          x + 4f,
          y,
          Math.max(1f, width - 8f),
          height,
          font(height < 23f ? 11 : 12, bold),
          textColor,
          1);
    } finally {
      g.dispose();
    }
  }

  static void segmented(
      Graphics2D graphics,
      String[] labels,
      int selectedIndex,
      float x,
      float y,
      float width,
      float height) {
    if (labels == null || labels.length == 0) {
      return;
    }
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(new Color(0xffeef1f5));
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 14f, 14f));
      float gap = 3f;
      float each = (width - gap * (labels.length - 1)) / labels.length;
      for (int index = 0; index < labels.length; index++) {
        float itemX = x + index * (each + gap);
        if (index == selectedIndex) {
          g.setColor(ACCENT);
          g.fill(new RoundRectangle2D.Float(itemX, y + 2f, each, height - 4f, 11f, 11f));
          textBox(
              g,
              labels[index],
              itemX + 4f,
              y + 2f,
              Math.max(1f, each - 8f),
              height - 4f,
              font(12, true),
              Color.WHITE,
              1);
        } else {
          textBox(
              g,
              labels[index],
              itemX + 4f,
              y + 2f,
              Math.max(1f, each - 8f),
              height - 4f,
              font(12, false),
              MUTED,
              1);
        }
      }
    } finally {
      g.dispose();
    }
  }

  static void progressBar(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      double ratio,
      Color track,
      Color fill) {
    float safe = Math.max(0f, Math.min(1f, (float) ratio));
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(track);
      g.fill(new RoundRectangle2D.Float(x, y, width, height, height, height));
      if (safe > 0f) {
        g.setColor(fill);
        g.fill(
            new RoundRectangle2D.Float(
                x, y, Math.max(height, width * safe), height, height, height));
      }
    } finally {
      g.dispose();
    }
  }

  static void scrollbar(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      double thumbRatio,
      double offsetRatio) {
    float safeRatio = Math.max(0.08f, Math.min(1f, (float) thumbRatio));
    float thumbH = Math.max(18f, height * safeRatio);
    float travel = Math.max(0f, height - thumbH);
    float safeOffset = Math.max(0f, Math.min(1f, (float) offsetRatio));
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(new Color(0xffeef1f5));
      g.fill(new RoundRectangle2D.Float(x, y, width, height, width, width));
      g.setColor(new Color(0xffaab4c3));
      g.fill(new RoundRectangle2D.Float(x, y + travel * safeOffset, width, thumbH, width, width));
    } finally {
      g.dispose();
    }
  }

  static void stackedBar(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      double[] values,
      Color[] colors) {
    double total = 0d;
    for (double value : values) {
      total += Math.max(0d, value);
    }
    if (total <= 0d) {
      return;
    }
    float gap = 2f;
    float available = width - gap * Math.max(0, values.length - 1);
    float cursor = x;
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      for (int index = 0; index < values.length; index++) {
        float segment = (float) (available * Math.max(0d, values[index]) / total);
        if (segment <= 0f) {
          continue;
        }
        g.setColor(colors[index % colors.length]);
        g.fill(new RoundRectangle2D.Float(cursor, y, segment, height, height, height));
        cursor += segment + gap;
      }
    } finally {
      g.dispose();
    }
  }

  static void sparkline(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      double[] points,
      Color color) {
    if (points == null || points.length < 2 || width <= 2f || height <= 2f) {
      return;
    }
    double minimum = Double.POSITIVE_INFINITY;
    double maximum = Double.NEGATIVE_INFINITY;
    for (double point : points) {
      minimum = Math.min(minimum, point);
      maximum = Math.max(maximum, point);
    }
    double span = Math.max(1e-9, maximum - minimum);
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      Path2D.Float line = new Path2D.Float();
      for (int index = 0; index < points.length; index++) {
        float px = x + width * index / (points.length - 1f);
        float py = y + height - (float) ((points[index] - minimum) / span) * height;
        if (index == 0) {
          line.moveTo(px, py);
        } else {
          line.lineTo(px, py);
        }
      }
      g.setColor(color);
      g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      g.draw(line);
      float lastX = x + width;
      float lastY = y + height - (float) ((points[points.length - 1] - minimum) / span) * height;
      g.fill(new RoundRectangle2D.Float(lastX - 2.5f, lastY - 2.5f, 5f, 5f, 5f, 5f));
    } finally {
      g.dispose();
    }
  }

  static void hairline(Graphics2D graphics, float x1, float y1, float x2, float y2, Color color) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(color);
      g.setStroke(new BasicStroke(1f));
      g.drawLine(Math.round(x1), Math.round(y1), Math.round(x2), Math.round(y2));
    } finally {
      g.dispose();
    }
  }

  static void tooltip(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      String title,
      String value,
      String line1,
      String line2,
      String line3) {
    float height = line3 == null ? 98f : 122f;
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      UiTheme.Colors colors = UiTheme.defaults().colors();
      g.setColor(new Color(colors.surfaceAlternate(), true));
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 12f, 12f));
      g.setStroke(new BasicStroke(1f));
      g.setColor(new Color(colors.border(), true));
      g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, 12f, 12f));
      int muted = colors.readableText(colors.mutedText(), colors.surfaceAlternate());
      int text = colors.readableText(colors.text(), colors.surfaceAlternate());
      text(g, title, x + 12f, y + 22f, width - 24f, font(12, false), new Color(muted, true));
      text(g, value, x + 12f, y + 47f, width - 24f, font(20, true), new Color(text, true));
      text(g, line1, x + 12f, y + 69f, width - 24f, font(12, false), new Color(text, true));
      text(g, line2, x + 12f, y + 88f, width - 24f, font(12, false), new Color(muted, true));
      if (line3 != null) {
        text(g, line3, x + 12f, y + 107f, width - 24f, font(12, false), new Color(muted, true));
      }
    } finally {
      g.dispose();
    }
  }

  static List<String> lines(
      Graphics2D graphics, String text, Font font, float maxWidth, int maxLines) {
    List<String> result = new ArrayList<String>();
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setFont(font);
      FontMetrics metrics = g.getFontMetrics();
      String remaining = PreviewCopyV1.t(text == null ? "" : text);
      while (!remaining.isEmpty() && result.size() < maxLines) {
        int count = 1;
        while (count < remaining.length()
            && metrics.stringWidth(remaining.substring(0, count + 1)) <= maxWidth) {
          count++;
        }
        if (count <= 1 && metrics.stringWidth(remaining) > maxWidth) {
          count = Math.max(1, remaining.length());
        }
        // 只有当本行因宽度不足尚未吃完整段时才需要回退到词边界。
        // 整段可放入 maxWidth 时 count 已等于 remaining.length()，继续找最后一个空格
        // 会把末尾单词误留到下一行，并在 maxLines=1 时错误报告为截断。
        if (count < remaining.length()) {
          int breakAt = remaining.lastIndexOf(' ', count);
          if (breakAt > Math.max(2, count / 2)) {
            count = breakAt;
          }
        }
        String line = remaining.substring(0, count).trim();
        if (line.isEmpty()) {
          break;
        }
        result.add(line);
        remaining = remaining.substring(count).trim();
      }
      if (!remaining.isEmpty() && !result.isEmpty()) {
        int lastIndex = result.size() - 1;
        String fitted = fit(g, result.get(lastIndex) + "...", maxWidth);
        result.set(lastIndex, fitted);
        String report =
            "TRUNCATED_PREVIEW_TEXT="
                + escapeDiagnostic(text)
                + " fitted="
                + escapeDiagnostic(fitted)
                + " maxWidth="
                + String.format(Locale.ROOT, "%.1f", maxWidth)
                + " maxLines="
                + maxLines;
        if (REPORTED_TRUNCATIONS.add(report)) {
          System.err.println(report);
        }
      }
    } finally {
      g.dispose();
    }
    return result;
  }

  static String fit(Graphics2D graphics, String value, float maxWidth) {
    String source = value == null ? "" : value;
    if (maxWidth <= 0f) {
      return "";
    }
    FontMetrics metrics = graphics.getFontMetrics();
    if (metrics.stringWidth(source) <= maxWidth) {
      return source;
    }
    String suffix = "...";
    int suffixWidth = metrics.stringWidth(suffix);
    if (suffixWidth > maxWidth) {
      return "";
    }
    int length = source.length();
    while (length > 0
        && metrics.stringWidth(source.substring(0, length)) + suffixWidth > maxWidth) {
      length--;
    }
    String fitted = source.substring(0, Math.max(0, length)) + suffix;
    // 预览文本被截断时必须留下可检索证据，避免只靠逐张截图才能发现英文布局溢出。
    String report =
        "TRUNCATED_PREVIEW_TEXT="
            + escapeDiagnostic(source)
            + " fitted="
            + escapeDiagnostic(fitted)
            + " maxWidth="
            + String.format(Locale.ROOT, "%.1f", maxWidth)
            + " font="
            + String.format(Locale.ROOT, "%.1f", graphics.getFont().getSize2D())
            + (graphics.getFont().isBold() ? " bold" : " regular");
    if (REPORTED_TRUNCATIONS.add(report)) {
      System.err.println(report);
    }
    return fitted;
  }

  private static String escapeDiagnostic(String value) {
    StringBuilder escaped = new StringBuilder();
    for (int offset = 0; offset < value.length(); ) {
      int codePoint = value.codePointAt(offset);
      if (codePoint == '\\') {
        escaped.append("\\\\");
      } else if (codePoint == '\n') {
        escaped.append("\\n");
      } else if (codePoint == '\r') {
        escaped.append("\\r");
      } else if (codePoint == '\t') {
        escaped.append("\\t");
      } else if (codePoint < 0x20 || codePoint == 0x7f) {
        escaped.append(String.format(Locale.ROOT, "\\u%04x", codePoint));
      } else {
        escaped.appendCodePoint(codePoint);
      }
      offset += Character.charCount(codePoint);
    }
    return escaped.toString();
  }
}
