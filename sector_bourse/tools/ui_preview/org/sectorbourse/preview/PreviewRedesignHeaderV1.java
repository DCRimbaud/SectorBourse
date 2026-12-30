/*
 * 职责：离屏绘制重做方案的顶部命令栏，包含主导航、紧凑行业行情、预留入口、时间资金摘要和关闭按钮。
 * 输入/输出：标题栏逻辑边界输出 Java2D 示意像素；不读取游戏、运行时、存档或正式数据。
 * 边界：只用于方案评审，交易总监与指数按钮为不可点击占位，真实交互尚未接入。
 * 最近修改：2026-12-29。
 */
package org.sectorbourse.preview;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** 重做方案顶部命令栏；紧凑行业读数把中段空间让给后续期货/合约等功能。 */
final class PreviewRedesignHeaderV1 {
  private PreviewRedesignHeaderV1() {}

  static void draw(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds header,
      TradingWorkstationPreview.Workspace workspace,
      long animationTimeNanos) {
    PreviewRedesignPrimitivesV1.enableQuality(graphics);
    float x = header.x();
    float y = header.y();
    float width = header.width();
    float height = header.height();
    // 命令栏是主壳体上的独立承力模块，使用三段式装甲外框；内部导航槽再保持内凹结构。
    PreviewRedesignPrimitivesV1.armorPanel(
        graphics,
        x + 1f,
        y + 1f,
        Math.max(1f, width - 2f),
        Math.max(1f, height - 2f),
        PreviewRedesignPrimitivesV1.CARD_ALT,
        PreviewRedesignPrimitivesV1.LINE);
    float cursor = x + 10f;
    String[] navLabels =
        PreviewCopyV1.english()
            ? new String[] {"Trade", "Markets", "Orders", "Account", "Firms"}
            : new String[] {"交易", "行情", "订单", "账户", "公司"};
    String[] navIds = {"instrument", "markets", "orders", "account", "company"};
    float navW = PreviewCopyV1.english() ? 62f : 55f;
    float navGap = 4f;
    // 轨道左右各预留 4px，选中滑块与轨道保持同一中心线，避免一侧贴边。
    float grooveX = cursor - 4f;
    float grooveY = y + 5f;
    float grooveW = navLabels.length * navW + (navLabels.length - 1) * navGap + 8f;
    float grooveH = height - 10f;
    drawNavGroove(graphics, grooveX, grooveY, grooveW, grooveH);
    for (int index = 0; index < navLabels.length; index++) {
      boolean selected = !"porthole".equals(workspace.id()) && workspace.id().equals(navIds[index]);
      drawNavButton(
          graphics, navLabels[index], cursor, y + 9f, navW, height - 18f, selected, true, true);
      cursor += navW + navGap;
    }
    float tickerX = cursor + 8f;
    drawSectorTicker(graphics, tickerX, y + 4f, 430f, height - 8f);
    float futureX = tickerX + 438f;
    drawNavButton(
        graphics,
        copy("交易总监", "Desk"),
        futureX,
        y + 7f,
        68f,
        height - 14f,
        false,
        false,
        false);
    drawNavButton(
        graphics,
        copy("指数", "Indices"),
        futureX + 72f,
        y + 7f,
        54f,
        height - 14f,
        false,
        false,
        false);

    float right = x + width - 8f;
    float closeW = 82f;
    drawNavButton(
        graphics,
        copy("关闭 [ESC]", "Close [ESC]"),
        right - closeW,
        y + 7f,
        closeW,
        height - 14f,
        false,
        true,
        false);
    float portholeW = 60f;
    float portholeX = right - closeW - 6f - portholeW;
    drawNavButton(
        graphics,
        copy("舷窗", "Porthole"),
        portholeX,
        y + 7f,
        portholeW,
        height - 14f,
        "porthole".equals(workspace.id()),
        true,
        false);
    float fundsRight = portholeX - 8f;
    float fundsW = 330f;
    float fundsX = fundsRight - fundsW;
    drawFundsSummary(graphics, fundsX, y + 4f, fundsW, height - 8f);
    float timeW = 128f;
    float timeX = fundsX - 8f - timeW;
    drawTime(graphics, timeX, y + 4f, timeW, height - 8f);
  }

  private static void drawNavButton(
      Graphics2D graphics,
      String label,
      float x,
      float y,
      float width,
      float height,
      boolean selected,
      boolean enabled,
      boolean recessed) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      Color fill;
      Color border;
      Color text;
      if (recessed) {
        // 分段控件只保留一个共享选中滑块；未选项直接坐在轨道上，不再画独立胶囊。
        if (selected) {
          fill = new Color(0xff125d86);
          border = new Color(0xff0b4566);
          text = Color.WHITE;
        } else {
          fill = new Color(0x00ffffff, true);
          border = new Color(0x00ffffff, true);
          text = enabled ? PreviewRedesignPrimitivesV1.MUTED : new Color(0xff97a1ad);
        }
      } else if (selected) {
        fill = new Color(0xff125d86);
        border = new Color(0xff0b4566);
        text = Color.WHITE;
      } else if (enabled) {
        fill = PreviewRedesignPrimitivesV1.CARD;
        border = PreviewRedesignPrimitivesV1.LINE_SOFT;
        text = PreviewRedesignPrimitivesV1.MUTED;
      } else {
        fill = PreviewRedesignPrimitivesV1.CARD_SOFT;
        border = PreviewRedesignPrimitivesV1.LINE_SOFT;
        text = new Color(0xff929ca8);
      }
      float radius = height * 0.5f;
      float diameter = radius * 2f;
      Path2D.Float controlShape =
          recessed
              ? roundedShape(x, y, width, height, diameter)
              : spacecraftControlShape(x, y, width, height);
      if (selected) {
        // 光源只围绕当前选中控件；3 层实线叠加形成冷蓝光晕，不为整条命令栏做泛光。
        g.setColor(new Color(0x2258c6e7, true));
        g.setStroke(new BasicStroke(5f));
        g.draw(controlShape);
        g.setColor(new Color(0x5558c6e7, true));
        g.setStroke(new BasicStroke(2.4f));
        g.draw(controlShape);
        g.setColor(new Color(0x1f0c1b2d, true));
        g.fill(
            recessed
                ? roundedShape(x, y + 1.5f, width, height, diameter)
                : spacecraftControlShape(x, y + 1.5f, width, height));
      }
      if (fill.getAlpha() > 0) {
        g.setColor(fill);
        g.fill(controlShape);
      }
      if (border.getAlpha() > 0) {
        g.setColor(border);
        g.setStroke(new BasicStroke(1f));
        g.draw(controlShape);
      }
      PreviewRedesignPrimitivesV1.textBox(
          g,
          label,
          x + 4f,
          y,
          width - 8f,
          height,
          PreviewRedesignPrimitivesV1.font(12, selected),
          text,
          1);
    } finally {
      g.dispose();
    }
  }

  private static void drawNavGroove(
      Graphics2D graphics, float x, float y, float width, float height) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      float radius = height * 0.5f;
      RoundRectangle2D.Float shape =
          new RoundRectangle2D.Float(x, y, width, height, radius * 2f, radius * 2f);
      // 单一中性浅灰轨道承托所有选项，避免彩色胶囊堆叠。
      g.setColor(new Color(0xffe6eff7));
      g.fill(shape);
      g.setColor(new Color(0xff9db3c7));
      g.setStroke(new BasicStroke(1.2f));
      g.draw(
          new RoundRectangle2D.Float(
              x + 0.6f, y + 0.6f, width - 1.2f, height - 1.2f, radius * 2f, radius * 2f));
    } finally {
      g.dispose();
    }
  }

  private static void drawSectorTicker(
      Graphics2D graphics, float x, float y, float width, float height) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(new Color(0xffeef5fb));
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 12f, 12f));
      g.setColor(PreviewRedesignPrimitivesV1.LINE_SOFT);
      g.setStroke(new BasicStroke(1f));
      g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, 12f, 12f));
    } finally {
      g.dispose();
    }
    String[] names = {"农业", "水产", "采矿", "精炼", "能源加工", "重工业", "消费品", "服务"};
    String[] changes = {
      "+0.06%", "-0.12%", "+0.70%", "+0.20%", "+0.31%", "-0.44%", "+0.18%", "-0.03%"
    };
    float cellW = width / 4f;
    float rowH = height / 2f;
    for (int index = 0; index < names.length; index++) {
      int col = index % 4;
      int row = index / 4;
      float cellX = x + col * cellW + 8f;
      float baseline = y + row * rowH + 16f;
      Graphics2D g2 = (Graphics2D) graphics.create();
      try {
        g2.setFont(PreviewRedesignPrimitivesV1.font(10, false));
        g2.setColor(PreviewRedesignPrimitivesV1.MUTED);
        String label = PreviewCopyV1.t(names[index]);
        g2.drawString(label, Math.round(cellX), Math.round(baseline));
        int labelW = g2.getFontMetrics().stringWidth(label);
        Color changeColor =
            changes[index].startsWith("+")
                ? PreviewRedesignPrimitivesV1.positiveTone()
                : changes[index].startsWith("-")
                    ? PreviewRedesignPrimitivesV1.negativeTone()
                    : PreviewRedesignPrimitivesV1.MUTED;
        g2.setFont(PreviewRedesignPrimitivesV1.font(10, true));
        g2.setColor(changeColor);
        g2.drawString(changes[index], Math.round(cellX + labelW + 6f), Math.round(baseline));
      } finally {
        g2.dispose();
      }
    }
  }

  private static void drawFundsSummary(
      Graphics2D graphics, float x, float y, float width, float height) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(new Color(0xffeef5fb));
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 12f, 12f));
      g.setColor(PreviewRedesignPrimitivesV1.LINE_SOFT);
      g.setStroke(new BasicStroke(1f));
      g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, 12f, 12f));
    } finally {
      g.dispose();
    }
    float half = width / 2f;
    drawFundsCell(graphics, x + 8f, y + 5f, half - 12f, copy("净资产", "Net assets"), "1.24M cr");
    drawFundsCell(graphics, x + half + 4f, y + 5f, half - 12f, copy("现金余额", "Cash"), "824.20K cr");
    drawFundsCell(graphics, x + 8f, y + 23f, half - 12f, copy("总负债", "Debt"), "428.60K cr");
    drawFundsCell(
        graphics, x + half + 4f, y + 23f, half - 12f, copy("可用保证金", "Avail. margin"), "612.40K cr");
  }

  private static void drawFundsCell(
      Graphics2D graphics, float x, float y, float width, String label, String value) {
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x,
        y + 10f,
        width * 0.56f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        value,
        x + width,
        y + 10f,
        width * 0.44f,
        PreviewRedesignPrimitivesV1.font(10, true),
        PreviewRedesignPrimitivesV1.TEXT);
  }

  private static void drawTime(Graphics2D graphics, float x, float y, float width, float height) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(new Color(0xffeef5fb));
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 12f, 12f));
      g.setColor(PreviewRedesignPrimitivesV1.LINE_SOFT);
      g.setStroke(new BasicStroke(1f));
      g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, 12f, 12f));
    } finally {
      g.dispose();
    }
    PreviewRedesignPrimitivesV1.textCenter(
        graphics,
        "3月 26日, 206",
        x + width * 0.5f,
        y + 16f,
        width - 8f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textCenter(
        graphics,
        "12:21",
        x + width * 0.5f,
        y + 33f,
        width - 8f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewRedesignPrimitivesV1.TEXT);
  }

  private static String copy(String zhHans, String enUs) {
    return PreviewCopyV1.english() ? enUs : zhHans;
  }

  private static Path2D.Float roundedShape(
      float x, float y, float width, float height, float diameter) {
    return new Path2D.Float(new RoundRectangle2D.Float(x, y, width, height, diameter, diameter));
  }

  private static Path2D.Float spacecraftControlShape(float x, float y, float width, float height) {
    // 主按钮采用对角切角装甲轮廓，替代网页式全圆角。
    float cut = Math.min(7f, Math.min(width, height) * 0.3f);
    float small = Math.min(3f, cut * 0.45f);
    Path2D.Float shape = new Path2D.Float();
    shape.moveTo(x + cut, y);
    shape.lineTo(x + width - small, y);
    shape.lineTo(x + width, y + small);
    shape.lineTo(x + width, y + height - cut);
    shape.lineTo(x + width - cut, y + height);
    shape.lineTo(x + small, y + height);
    shape.lineTo(x, y + height - small);
    shape.lineTo(x, y + cut);
    shape.closePath();
    return shape;
  }
}
