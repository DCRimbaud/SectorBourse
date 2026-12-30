/*
 * 职责：离屏绘制账户页组件化重做示意，覆盖 KPI 条、风险刻度、持仓、资金/保证金、动态页签、资金操作和交易日历。
 * 输入/输出：工作区逻辑边界输出 Java2D 示意像素；不读取游戏、运行时、存档或正式数据。
 * 边界：只用于方案评审；未接入 retained UI，不代表游戏内最终布局或交互验收。
 * 最近修改：2026-12-29。
 */
package org.sectorbourse.preview;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Arc2D;
import java.awt.geom.RoundRectangle2D;
import java.util.Locale;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;

/** 账户页重做预览；组件按一屏一个问题组织，不使用大舷窗。 */
final class PreviewAccountRedesignV1 {
  private PreviewAccountRedesignV1() {}

  private static Color gain() {
    return PreviewRedesignPrimitivesV1.positiveTone();
  }

  private static Color loss() {
    return PreviewRedesignPrimitivesV1.negativeTone();
  }

  static void drawMain(Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.enableQuality(graphics);
    PreviewRedesignPrimitivesV1.backdrop(graphics, x, y, width, height);
    if (PreviewTradingCalendarRedesignV1.isActive()) {
      PreviewTradingCalendarRedesignV1.drawMain(graphics, x, y, width, height);
      return;
    }
    float pad = 8f;
    float gap = 10f;
    float innerX = x + pad;
    float innerY = y + pad;
    float innerW = Math.max(1f, width - pad * 2f);
    float innerH = Math.max(1f, height - pad * 2f);
    float metricH = Math.max(84f, Math.min(104f, innerH * 0.125f));
    float riskH = Math.max(82f, Math.min(90f, innerH * 0.105f));
    float activityH = Math.max(184f, Math.min(218f, innerH * 0.25f));
    float middleH = Math.max(210f, innerH - metricH - riskH - activityH - gap * 3f);
    drawMetricStrip(graphics, innerX, innerY, innerW, metricH);
    float riskY = innerY + metricH + gap;
    drawRiskStrip(graphics, innerX, riskY, innerW, riskH);
    float middleY = riskY + riskH + gap;
    float leftW = Math.max(480f, (innerW - gap) * 0.68f);
    float rightW = Math.max(250f, innerW - gap - leftW);
    drawPositionsPanel(graphics, innerX, middleY, leftW, middleH);
    float sideX = innerX + leftW + gap;
    float sideH = Math.max(110f, (middleH - gap) * 0.5f);
    drawFundingPanel(graphics, sideX, middleY, rightW, sideH);
    drawMarginPanel(graphics, sideX, middleY + sideH + gap, rightW, middleH - sideH - gap);
    float activityY = middleY + middleH + gap;
    drawActivityPanel(
        graphics, innerX, activityY, innerW, Math.max(160f, innerH - (activityY - innerY)));
  }

  static void drawInspector(Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.enableQuality(graphics);
    PreviewRedesignPrimitivesV1.backdrop(graphics, x, y, width, height);
    if (PreviewTradingCalendarRedesignV1.isActive()) {
      PreviewTradingCalendarRedesignV1.drawInspector(graphics, x, y, width, height);
      return;
    }
    float pad = 10f;
    float gap = 10f;
    float innerX = x + pad;
    float innerY = y + pad;
    float innerW = Math.max(1f, width - pad * 2f);
    float innerH = Math.max(1f, height - pad * 2f);
    float walletH = Math.max(184f, Math.min(200f, innerH * 0.24f));
    float obligationH = Math.max(184f, Math.min(204f, innerH * 0.24f));
    float calendarH = Math.max(250f, innerH - walletH - obligationH - gap * 2f);
    drawWalletPanel(graphics, innerX, innerY, innerW, walletH);
    drawCalendarPanel(graphics, innerX, innerY + walletH + gap, innerW, calendarH);
    drawObligationsPanel(
        graphics, innerX, innerY + walletH + calendarH + gap * 2f, innerW, obligationH);
  }

  private static void drawMetricStrip(
      Graphics2D graphics, float x, float y, float width, float height) {
    float gap = 8f;
    float tileW = (width - gap * 3f) / 4f;
    for (int index = 0; index < 4; index++) {
      float tileX = x + index * (tileW + gap);
      PreviewRedesignPrimitivesV1.panelSoft(
          graphics,
          tileX,
          y,
          tileW,
          height,
          index == 0
              ? PreviewRedesignPrimitivesV1.CARD_SELECTED
              : index == 1
                  ? PreviewRedesignPrimitivesV1.CARD_ALT
                  : index == 2
                      ? PreviewRedesignPrimitivesV1.CARD_MINT
                      : PreviewRedesignPrimitivesV1.CARD_SAND,
          index == 0 ? new Color(0x331d4ed8) : PreviewRedesignPrimitivesV1.LINE_SOFT);
      drawMetricTile(graphics, tileX + 14f, y + 14f, tileW - 28f, height - 28f, index);
    }
  }

  private static void drawMetricTile(
      Graphics2D graphics, float x, float y, float width, float height, int index) {
    String label;
    String value;
    String baseline;
    Color valueColor = PreviewRedesignPrimitivesV1.TEXT;
    Color baselineColor = PreviewRedesignPrimitivesV1.MUTED;
    if (index == 0) {
      label = "账户权益";
      value = "1.24M cr";
      baseline = "↑ 1.62% 本月";
      baselineColor = gain();
    } else if (index == 1) {
      label = "现金余额";
      value = "824.20K cr";
      baseline = "可用 612.40K";
    } else if (index == 2) {
      label = "持仓市值";
      value = "415.80K cr";
      baseline = "净敞口 +349.40K";
    } else {
      label = "今日盈亏";
      value = "+18.40K cr";
      baseline = "↑ 1.51% 当日";
      valueColor = gain();
      baselineColor = gain();
    }
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x,
        y + 22f,
        width - 76f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        value,
        x,
        y + 50f,
        width - 92f,
        PreviewRedesignPrimitivesV1.font(24, true),
        valueColor);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        baseline,
        x,
        y + height - 5f,
        width - 92f,
        PreviewRedesignPrimitivesV1.font(11, index == 0 || index == 3),
        baselineColor);
    float visualX = x + width - 78f;
    float visualY = y + 25f;
    if (index == 0) {
      PreviewRedesignPrimitivesV1.sparkline(
          graphics,
          visualX,
          visualY,
          72f,
          28f,
          new double[] {5.2, 5.0, 5.6, 5.9, 6.4, 6.2, 6.8, 7.1, 7.6, 8.0},
          PreviewRedesignPrimitivesV1.ACCENT);
    } else if (index == 1) {
      PreviewRedesignPrimitivesV1.stackedBar(
          graphics,
          visualX,
          visualY + 10f,
          72f,
          8f,
          new double[] {612.4, 211.8},
          new Color[] {PreviewRedesignPrimitivesV1.ACCENT, new Color(0xffb8c7e8)});
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          "74% 可用",
          visualX + 72f,
          visualY + 35f,
          72f,
          PreviewRedesignPrimitivesV1.font(10, false),
          PreviewRedesignPrimitivesV1.SUBTLE);
    } else if (index == 2) {
      PreviewRedesignPrimitivesV1.stackedBar(
          graphics,
          visualX,
          visualY + 10f,
          72f,
          8f,
          new double[] {512.0, 96.0},
          new Color[] {gain(), loss()});
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          "多 84%",
          visualX + 72f,
          visualY + 35f,
          72f,
          PreviewRedesignPrimitivesV1.font(10, false),
          PreviewRedesignPrimitivesV1.SUBTLE);
    } else {
      PreviewRedesignPrimitivesV1.sparkline(
          graphics,
          visualX,
          visualY,
          72f,
          28f,
          new double[] {0.8, 1.1, 0.9, 1.6, 2.2, 1.9, 2.8, 3.4, 3.0, 4.1},
          gain());
    }
  }

  private static void drawRiskStrip(
      Graphics2D graphics, float x, float y, float width, float height) {
    float gap = 8f;
    float leftW = 260f;
    float rightW = 244f;
    float gaugeW = Math.max(200f, width - leftW - rightW - gap * 2f);
    float gaugeX = x + leftW + gap;
    float rightX = gaugeX + gaugeW + gap;
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        x,
        y,
        leftW,
        height,
        PreviewRedesignPrimitivesV1.CARD_MINT,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        gaugeX,
        y,
        gaugeW,
        height,
        PreviewRedesignPrimitivesV1.CARD_ALT,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        rightX,
        y,
        rightW,
        height,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "风险状态",
        x + 14f,
        y + 22f,
        82f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "健康",
        x + 14f,
        y + 32f,
        64f,
        26f,
        PreviewRedesignPrimitivesV1.GREEN_SOFT,
        new Color(0x5524a06b),
        PreviewRedesignPrimitivesV1.GREEN,
        true);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "保证金率",
        x + 92f,
        y + 22f,
        leftW - 104f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textBox(
        graphics,
        "184.2%",
        x + 92f,
        y + 32f,
        leftW - 106f,
        26f,
        PreviewRedesignPrimitivesV1.font(20, true),
        PreviewRedesignPrimitivesV1.TEXT,
        0);
    drawMarginGauge(graphics, gaugeX + 14f, y + 8f, gaugeW - 28f, 46f);
    PreviewRedesignPrimitivesV1.textBox(
        graphics,
        "最大可买",
        rightX + 14f,
        y + 12f,
        90f,
        24f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED,
        0);
    PreviewRedesignPrimitivesV1.textBox(
        graphics,
        "4,200 股",
        rightX + 104f,
        y + 12f,
        rightW - 118f,
        24f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT,
        2);
    PreviewRedesignPrimitivesV1.textBox(
        graphics,
        "强平缓冲",
        rightX + 14f,
        y + 42f,
        90f,
        24f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED,
        0);
    PreviewRedesignPrimitivesV1.textBox(
        graphics,
        "196.00K cr",
        rightX + 104f,
        y + 42f,
        rightW - 118f,
        24f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.GREEN,
        2);
  }

  private static void drawMarginGauge(
      Graphics2D graphics, float x, float y, float width, float height) {
    float barY = y + 6f;
    float barH = 12f;
    float redEnd = x + width * 0.46f / 2f;
    float maintainEnd = x + width * 0.60f / 2f;
    float warnEnd = x + width * 0.70f / 2f;
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(new Color(0xfff6d8d4));
      g.fill(new RoundRectangle2D.Float(x, barY, redEnd - x, barH, 10f, 10f));
      g.setColor(new Color(0xffffe7c2));
      g.fill(new RoundRectangle2D.Float(redEnd, barY, maintainEnd - redEnd, barH, 2f, 2f));
      g.setColor(new Color(0xfffff1cc));
      g.fill(new RoundRectangle2D.Float(maintainEnd, barY, warnEnd - maintainEnd, barH, 2f, 2f));
      g.setColor(new Color(0xffd6efe5));
      g.fill(new RoundRectangle2D.Float(warnEnd, barY, x + width - warnEnd, barH, 10f, 10f));
      g.setColor(new Color(0x661f2937));
      g.setStroke(new java.awt.BasicStroke(1.2f));
      float markerX = x + width * (184.2f / 200f);
      g.setColor(new Color(0x331d4ed8, true));
      g.fill(new java.awt.geom.Ellipse2D.Float(markerX - 9f, barY - 7f, 18f, 18f));
      g.drawLine(
          Math.round(markerX),
          Math.round(barY - 5f),
          Math.round(markerX),
          Math.round(barY + barH + 5f));
      g.setColor(PreviewRedesignPrimitivesV1.ACCENT);
      g.fill(new RoundRectangle2D.Float(markerX - 3f, barY - 7f, 6f, 6f, 6f, 6f));
    } finally {
      g.dispose();
    }
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "风险刻度",
        x,
        y + 38f,
        90f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "强平 46%",
        x,
        y + 58f,
        90f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "维持 60%",
        x + width * 0.30f - 24f,
        y + 58f,
        76f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "预警 70%",
        x + width * 0.35f - 6f,
        y + 58f,
        76f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "200%",
        x + width,
        y + 58f,
        48f,
        PreviewRedesignPrimitivesV1.font(10, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
  }

  private static void drawPositionsPanel(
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
        "持仓",
        x + 16f,
        y + 27f,
        80f,
        PreviewRedesignPrimitivesV1.font(15, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "4 项",
        x + 60f,
        y + 10f,
        44f,
        23f,
        PreviewRedesignPrimitivesV1.CHIP_GREY,
        null,
        PreviewRedesignPrimitivesV1.SUBTLE,
        false);
    PreviewRedesignPrimitivesV1.segmented(
        graphics, new String[] {"全部", "多头", "空头"}, 0, x + width - 168f, y + 8f, 152f, 27f);
    float innerX = x + 14f;
    float innerW = width - 28f;
    float[] fractions = {0.25f, 0.08f, 0.10f, 0.11f, 0.11f, 0.13f, 0.12f, 0.10f};
    String[] headers = {"公司", "方向", "数量", "成本", "现价", "市值", "盈亏", "占比"};
    float cursor = innerX;
    for (int index = 0; index < headers.length; index++) {
      float colW = innerW * fractions[index];
      int alignment = index == 0 || index == 1 ? 0 : 2;
      PreviewRedesignPrimitivesV1.textBox(
          graphics,
          headers[index],
          cursor,
          y + 45f,
          colW - 6f,
          23f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED,
          alignment);
      cursor += colW;
    }

    String[][] rows = {
      {"天工集团", "多", "100", "1,326.00", "1,367.70", "136.77K", "+4.17K", "32.9%"},
      {"哈尔登民生集团", "多", "80", "1,081.50", "1,122.00", "89.76K", "+3.24K", "21.6%"},
      {"奥雷利安工业集团", "空", "-40", "1,638.00", "1,596.00", "63.84K", "+1.68K", "15.4%"},
      {"远洋系统集团", "多", "120", "970.50", "1,026.00", "123.12K", "+6.66K", "29.6%"},
      {"晶格材料集团", "多", "60", "840.00", "872.00", "52.32K", "+1.92K", "11.2%"},
      {"子午线金属集团", "多", "45", "760.00", "792.00", "35.64K", "+1.44K", "7.8%"}
    };
    Color[] companyColors = {
      PreviewRedesignPrimitivesV1.ACCENT,
      PreviewRedesignPrimitivesV1.PURPLE,
      PreviewRedesignPrimitivesV1.TEAL,
      new Color(0xff9a3412),
      new Color(0xff7c4d03),
      PreviewRedesignPrimitivesV1.INFO
    };
    double[] shares = {0.329, 0.216, 0.154, 0.296, 0.126, 0.086};
    float rowsTop = y + 72f;
    float footerReserve = 34f;
    float rowH = Math.max(44f, Math.min(58f, (height - 72f - footerReserve) / rows.length));
    for (int row = 0; row < rows.length; row++) {
      float rowY = rowsTop + row * rowH;
      if (row == 0) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
          g.setColor(PreviewRedesignPrimitivesV1.CARD_SELECTED);
          g.fill(new RoundRectangle2D.Float(x + 6f, rowY, width - 12f, rowH - 3f, 12f, 12f));
          g.setColor(new Color(0x331d4ed8));
          g.draw(
              new RoundRectangle2D.Float(x + 6.5f, rowY + 0.5f, width - 13f, rowH - 4f, 12f, 12f));
        } finally {
          g.dispose();
        }
      } else {
        PreviewRedesignPrimitivesV1.hairline(
            graphics, x + 12f, rowY, x + width - 12f, rowY, PreviewRedesignPrimitivesV1.LINE_SOFT);
      }
      cursor = innerX;
      for (int col = 0; col < rows[row].length; col++) {
        float colW = innerW * fractions[col];
        if (col == 0) {
          PreviewRedesignPrimitivesV1.textBox(
              graphics,
              rows[row][col],
              cursor,
              rowY,
              colW - 8f,
              rowH - 3f,
              PreviewRedesignPrimitivesV1.font(13, true),
              companyColors[row],
              0);
        } else if (col == 1) {
          boolean longSide = "多".equals(rows[row][col]);
          PreviewRedesignPrimitivesV1.chip(
              graphics,
              rows[row][col],
              cursor,
              rowY + (rowH - 24f) * 0.5f,
              44f,
              24f,
              longSide
                  ? PreviewRedesignPrimitivesV1.positiveSoft()
                  : PreviewRedesignPrimitivesV1.negativeSoft(),
              null,
              longSide ? gain() : loss(),
              true);
        } else if (col == 7) {
          PreviewRedesignPrimitivesV1.textBox(
              graphics,
              rows[row][col],
              cursor,
              rowY,
              colW - 8f,
              rowH - 3f,
              PreviewRedesignPrimitivesV1.font(12, false),
              PreviewRedesignPrimitivesV1.MUTED,
              2);
          float barX = cursor;
          float barW = colW - 12f;
          PreviewRedesignPrimitivesV1.progressBar(
              graphics,
              barX,
              rowY + rowH - 7f,
              barW,
              3f,
              shares[row] / 0.45,
              PreviewRedesignPrimitivesV1.LINE_SOFT,
              companyColors[row]);
        } else {
          Color color = PreviewRedesignPrimitivesV1.TEXT;
          if (col == 6) {
            color = rows[row][col].startsWith("+") ? gain() : loss();
          }
          PreviewRedesignPrimitivesV1.textBox(
              graphics,
              rows[row][col],
              cursor,
              rowY,
              colW - 8f,
              rowH - 3f,
              PreviewRedesignPrimitivesV1.font(12, col == 5 || col == 6),
              color,
              2);
        }
        cursor += colW;
      }
    }
    float footerY = y + height - 10f;
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        x + 8f,
        footerY - 18f,
        width - 16f,
        25f,
        PreviewRedesignPrimitivesV1.CARD_SOFT,
        null);
    PreviewRedesignPrimitivesV1.scrollbar(
        graphics, x + width - 7f, y + 50f, 3f, Math.max(36f, height - 72f), 0.66, 0.07);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "6 / 12",
        x + 18f,
        footerY,
        80f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "查看全部 →",
        x + width - 18f,
        footerY,
        100f,
        PreviewRedesignPrimitivesV1.font(11, true),
        PreviewRedesignPrimitivesV1.ACCENT);
  }

  private static void drawFundingPanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD_LAVENDER,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "资产构成",
        x + 16f,
        y + 26f,
        120f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "1.24M",
        x + width - 16f,
        y + 26f,
        80f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    double[] values = {612.4, 211.8, 415.8};
    Color[] colors = {
      PreviewRedesignPrimitivesV1.ACCENT, new Color(0xffc6d2ef), PreviewRedesignPrimitivesV1.TEAL
    };
    float radius = Math.max(38f, Math.min(52f, (height - 66f) * 0.42f));
    float cx = x + 74f;
    float cy = y + height * 0.59f;
    drawAssetDonut(graphics, cx, cy, radius, values, colors);
    float legendX = x + 140f;
    float legendW = Math.max(150f, width - 156f);
    float rowY = y + 70f;
    drawLegendRow(graphics, legendX, rowY, legendW, "可用现金", "612.40K", colors[0]);
    drawLegendRow(graphics, legendX, rowY + 35f, legendW, "冻结/应付", "211.80K", colors[1]);
    drawLegendRow(graphics, legendX, rowY + 70f, legendW, "持仓市值", "415.80K", colors[2]);
  }

  private static void drawAssetDonut(
      Graphics2D graphics, float cx, float cy, float radius, double[] values, Color[] colors) {
    double total = 0d;
    for (double value : values) {
      total += value;
    }
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      float angle = 90f;
      for (int index = 0; index < values.length; index++) {
        float extent = -(float) (360d * values[index] / Math.max(1d, total));
        g.setColor(colors[index]);
        g.fill(
            new Arc2D.Float(
                cx - radius, cy - radius, radius * 2f, radius * 2f, angle, extent, Arc2D.PIE));
        angle += extent;
      }
      float hole = radius * 0.59f;
      g.setColor(PreviewRedesignPrimitivesV1.CARD);
      g.fill(new java.awt.geom.Ellipse2D.Float(cx - hole, cy - hole, hole * 2f, hole * 2f));
    } finally {
      g.dispose();
    }
    PreviewRedesignPrimitivesV1.textCenter(
        graphics,
        "1.24M",
        cx,
        cy + 2f,
        radius * 1.3f,
        PreviewRedesignPrimitivesV1.font(15, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textCenter(
        graphics,
        "净资产",
        cx,
        cy + 19f,
        radius * 1.3f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
  }

  private static void drawLegendRow(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      String label,
      String value,
      Color swatch) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(swatch);
      g.fill(new RoundRectangle2D.Float(x, y - 8f, 8f, 8f, 4f, 4f));
    } finally {
      g.dispose();
    }
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x + 16f,
        y + 13f,
        Math.max(60f, width - 88f),
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        value,
        x + width,
        y + 13f,
        78f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewRedesignPrimitivesV1.TEXT);
  }

  private static void drawMarginPanel(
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
        "保证金",
        x + 16f,
        y + 26f,
        100f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "可用 124.00K",
        x + width - 16f,
        y + 26f,
        120f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewRedesignPrimitivesV1.ACCENT);
    float innerW = width - 32f;
    float top = y + 46f;
    drawMarginRow(
        graphics, x + 16f, top, innerW, "初始", "180.00K", 0.72, PreviewRedesignPrimitivesV1.ACCENT);
    drawMarginRow(
        graphics,
        x + 16f,
        top + 31f,
        innerW,
        "维持",
        "108.00K",
        0.43,
        PreviewRedesignPrimitivesV1.GREEN);
    drawMarginRow(
        graphics, x + 16f, top + 62f, innerW, "可用", "124.00K", 0.50, new Color(0xff7c9fe8));
    drawMarginRow(
        graphics,
        x + 16f,
        top + 97f,
        innerW,
        "强平缓冲",
        "196.00K",
        0.88,
        PreviewRedesignPrimitivesV1.TEAL);
  }

  private static void drawMarginRow(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      String label,
      String value,
      double ratio,
      Color color) {
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x,
        y + 11f,
        Math.max(72f, width - 106f),
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        value,
        x + width,
        y + 11f,
        90f,
        PreviewRedesignPrimitivesV1.font(13, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.progressBar(
        graphics, x, y + 18f, width, 5f, ratio, PreviewRedesignPrimitivesV1.LINE_SOFT, color);
  }

  private static void drawActivityPanel(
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
        "账户动态",
        x + 16f,
        y + 27f,
        100f,
        PreviewRedesignPrimitivesV1.font(15, true),
        PreviewRedesignPrimitivesV1.TEXT);
    String tab = System.getProperty("sxb.preview.accountTab", "ledger");
    int selected = "fills".equalsIgnoreCase(tab) ? 1 : ("risk".equalsIgnoreCase(tab) ? 2 : 0);
    PreviewRedesignPrimitivesV1.segmented(
        graphics, new String[] {"账本流水", "成交", "风险事件"}, selected, x + 120f, y + 8f, 330f, 28f);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "本月",
        x + width - 74f,
        y + 10f,
        58f,
        24f,
        PreviewRedesignPrimitivesV1.CHIP_GREY,
        null,
        PreviewRedesignPrimitivesV1.MUTED,
        false);
    if (selected == 1) {
      drawFillsActivity(graphics, x + 14f, y + 52f, width - 28f, height - 64f);
    } else if (selected == 2) {
      drawRiskActivity(graphics, x + 14f, y + 52f, width - 28f, height - 64f);
    } else {
      drawLedgerActivity(graphics, x + 14f, y + 52f, width - 28f, height - 64f);
    }
    PreviewRedesignPrimitivesV1.scrollbar(
        graphics, x + width - 7f, y + 50f, 3f, Math.max(36f, height - 62f), 0.62, 0.12);
  }

  private static void drawLedgerActivity(
      Graphics2D graphics, float x, float y, float width, float height) {
    String[] headers = {"时间", "类型", "说明", "现金影响", "状态"};
    float[] fractions = {0.15f, 0.11f, 0.43f, 0.16f, 0.15f};
    drawActivityHeader(graphics, x, y, width, headers, fractions);
    String[][] rows = {
      {"03-26 16:00", "成交", "买入 天工集团 40 股", "-54.71K", "已结算"},
      {"03-26 15:40", "股息", "月度股息入账", "+2.40K", "已入账"},
      {"03-25 23:59", "利息", "融资利息计提", "-18.40", "已扣款"},
      {"03-25 23:59", "借券", "借券费用计提", "-6.20", "已扣款"}
    };
    drawLedgerRows(graphics, x, y + 28f, width, height - 28f, rows, fractions);
  }

  private static void drawFillsActivity(
      Graphics2D graphics, float x, float y, float width, float height) {
    String[] headers = {"时间", "方向", "公司", "数量", "价格", "已实现盈亏"};
    float[] fractions = {0.12f, 0.09f, 0.31f, 0.12f, 0.13f, 0.23f};
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "成交",
        x,
        y + 2f,
        60f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "共 4 笔",
        x + width,
        y + 2f,
        80f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    float headerY = y + 22f;
    float cursor = x;
    for (int index = 0; index < headers.length; index++) {
      float colW = width * fractions[index];
      PreviewRedesignPrimitivesV1.textBox(
          graphics,
          headers[index],
          cursor,
          headerY,
          colW - 6f,
          24f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED,
          index < 2 ? 0 : 2);
      cursor += colW;
    }
    String[][] rows = {
      {"14:32", "买入", "天工集团", "40", "1,367.70", "-"},
      {"11:18", "卖出", "哈尔登民生集团", "25", "1,122.00", "+1.28K"},
      {"10:42", "买入", "远洋系统集团", "30", "1,026.00", "-"},
      {"09:58", "卖出", "奥雷利安工业集团", "10", "1,596.00", "+420.00"}
    };
    float rowH = 32f;
    for (int row = 0; row < rows.length; row++) {
      float rowY = headerY + 28f + row * rowH;
      PreviewRedesignPrimitivesV1.hairline(
          graphics, x, rowY, x + width, rowY, PreviewRedesignPrimitivesV1.LINE_SOFT);
      cursor = x;
      for (int col = 0; col < rows[row].length; col++) {
        float colW = width * fractions[col];
        if (col == 1) {
          boolean buy = "买入".equals(rows[row][col]);
          PreviewRedesignPrimitivesV1.chip(
              graphics,
              rows[row][col],
              cursor,
              rowY + 6f,
              34f,
              20f,
              buy
                  ? PreviewRedesignPrimitivesV1.positiveSoft()
                  : PreviewRedesignPrimitivesV1.negativeSoft(),
              null,
              buy ? gain() : loss(),
              true);
        } else {
          PreviewRedesignPrimitivesV1.textBox(
              graphics,
              rows[row][col],
              cursor,
              rowY,
              colW - 6f,
              rowH,
              PreviewRedesignPrimitivesV1.font(12, col == 5 && rows[row][col].startsWith("+")),
              col == 5 && rows[row][col].startsWith("+")
                  ? gain()
                  : PreviewRedesignPrimitivesV1.TEXT,
              col < 2 ? 0 : 2);
        }
        cursor += colW;
      }
    }
  }

  private static void drawRiskActivity(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "风险事件",
        x,
        y + 2f,
        80f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    float lineX = x + 12f;
    float top = y + 20f;
    PreviewRedesignPrimitivesV1.hairline(
        graphics, lineX, top, lineX, y + height - 8f, PreviewRedesignPrimitivesV1.LINE);
    String[][] rows = {
      {"03-26 16:01", "信息", "保证金检查通过", "健康"},
      {"03-25 16:00", "警告", "远洋系统集团接近预警线", "已恢复"},
      {"03-24 11:20", "信息", "融资利息次级扣款", "已扣款"}
    };
    float rowH = 38f;
    for (int row = 0; row < rows.length; row++) {
      float rowY = top + 4f + row * rowH;
      boolean warning = "警告".equals(rows[row][1]);
      Graphics2D g = (Graphics2D) graphics.create();
      try {
        g.setColor(
            warning ? PreviewRedesignPrimitivesV1.AMBER : PreviewRedesignPrimitivesV1.ACCENT);
        g.fill(new RoundRectangle2D.Float(lineX - 4f, rowY + 8f, 8f, 8f, 8f, 8f));
      } finally {
        g.dispose();
      }
      PreviewRedesignPrimitivesV1.text(
          graphics,
          rows[row][0],
          lineX + 18f,
          rowY + 16f,
          96f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.chip(
          graphics,
          rows[row][1],
          lineX + 118f,
          rowY + 2f,
          warning ? 56f : 40f,
          20f,
          warning
              ? PreviewRedesignPrimitivesV1.AMBER_SOFT
              : PreviewRedesignPrimitivesV1.ACCENT_SOFT,
          null,
          warning ? PreviewRedesignPrimitivesV1.AMBER : PreviewRedesignPrimitivesV1.ACCENT,
          true);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          rows[row][2],
          lineX + 170f,
          rowY + 16f,
          width - 310f,
          PreviewRedesignPrimitivesV1.font(12, false),
          PreviewRedesignPrimitivesV1.TEXT);
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          rows[row][3],
          x + width,
          rowY + 16f,
          90f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED);
    }
  }

  private static void drawActivityHeader(
      Graphics2D graphics, float x, float y, float width, String[] headers, float[] fractions) {
    float cursor = x;
    for (int index = 0; index < headers.length; index++) {
      float colW = width * fractions[index];
      PreviewRedesignPrimitivesV1.textBox(
          graphics,
          headers[index],
          cursor,
          y,
          colW - 8f,
          24f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED,
          index == 3 ? 2 : 0);
      cursor += colW;
    }
  }

  private static void drawLedgerRows(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      String[][] rows,
      float[] fractions) {
    float rowH = 32f;
    for (int row = 0; row < rows.length; row++) {
      float rowY = y + row * rowH;
      PreviewRedesignPrimitivesV1.hairline(
          graphics, x, rowY, x + width, rowY, PreviewRedesignPrimitivesV1.LINE_SOFT);
      float cursor = x;
      for (int col = 0; col < rows[row].length; col++) {
        float colW = width * fractions[col];
        if (col == 1) {
          Color chipColor = ledgerTypeColor(rows[row][col]);
          PreviewRedesignPrimitivesV1.chip(
              graphics,
              rows[row][col],
              cursor,
              rowY + 6f,
              Math.max(40f, colW - 14f),
              20f,
              ledgerTypeSoft(rows[row][col]),
              null,
              chipColor,
              true);
        } else {
          Color color = PreviewRedesignPrimitivesV1.TEXT;
          if (col == 3) {
            color = rows[row][col].startsWith("+") ? gain() : loss();
          } else if (col == 4) {
            color = PreviewRedesignPrimitivesV1.MUTED;
          }
          PreviewRedesignPrimitivesV1.textBox(
              graphics,
              rows[row][col],
              cursor,
              rowY,
              colW - 8f,
              rowH,
              PreviewRedesignPrimitivesV1.font(12, col == 3),
              color,
              col == 3 ? 2 : 0);
        }
        cursor += colW;
      }
    }
  }

  private static Color ledgerTypeColor(String type) {
    if ("成交".equals(type)) {
      return PreviewRedesignPrimitivesV1.ACCENT;
    }
    if ("股息".equals(type)) {
      return gain();
    }
    if ("利息".equals(type) || "借券".equals(type)) {
      return PreviewRedesignPrimitivesV1.AMBER;
    }
    return PreviewRedesignPrimitivesV1.MUTED;
  }

  private static Color ledgerTypeSoft(String type) {
    if ("成交".equals(type)) {
      return PreviewRedesignPrimitivesV1.ACCENT_SOFT;
    }
    if ("股息".equals(type)) {
      return PreviewRedesignPrimitivesV1.positiveSoft();
    }
    if ("利息".equals(type) || "借券".equals(type)) {
      return PreviewRedesignPrimitivesV1.AMBER_SOFT;
    }
    return PreviewRedesignPrimitivesV1.CHIP_GREY;
  }

  private static void drawWalletPanel(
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
        "资金划转",
        x + 16f,
        y + 27f,
        100f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        "可提 612.40K",
        x + width - 116f,
        y + 10f,
        100f,
        24f,
        PreviewRedesignPrimitivesV1.ACCENT_SOFT,
        null,
        PreviewRedesignPrimitivesV1.ACCENT,
        false);
    float fieldX = x + 16f;
    float fieldY = y + 45f;
    float fieldW = width - 32f;
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(PreviewRedesignPrimitivesV1.CARD_SOFT);
      g.fill(new RoundRectangle2D.Float(fieldX, fieldY, fieldW, 38f, 12f, 12f));
      g.setColor(PreviewRedesignPrimitivesV1.LINE);
      g.draw(new RoundRectangle2D.Float(fieldX + 0.5f, fieldY + 0.5f, fieldW - 1f, 37f, 12f, 12f));
    } finally {
      g.dispose();
    }
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "10,000",
        fieldX + 12f,
        fieldY + 26f,
        fieldW - 52f,
        PreviewRedesignPrimitivesV1.font(18, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "cr",
        fieldX + fieldW - 12f,
        fieldY + 25f,
        28f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    String[] quick = {"1K", "10K", "全部"};
    float quickX = x + 16f;
    for (int index = 0; index < quick.length; index++) {
      PreviewRedesignPrimitivesV1.chip(
          graphics,
          quick[index],
          quickX,
          y + 94f,
          62f,
          23f,
          PreviewRedesignPrimitivesV1.CHIP_GREY,
          null,
          PreviewRedesignPrimitivesV1.MUTED,
          false);
      quickX += 68f;
    }
    float buttonY = y + height - 54f;
    float buttonW = (width - 38f) / 2f;
    drawButton(
        graphics,
        "存入",
        x + 16f,
        buttonY,
        buttonW,
        34f,
        PreviewRedesignPrimitivesV1.ACCENT,
        Color.WHITE,
        true);
    drawButton(
        graphics,
        "取出",
        x + 22f + buttonW,
        buttonY,
        buttonW,
        34f,
        PreviewRedesignPrimitivesV1.CARD_SOFT,
        PreviewRedesignPrimitivesV1.ACCENT,
        false);
  }

  private static void drawCalendarPanel(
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
        "交易日历",
        x + 16f,
        y + 27f,
        100f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        "206-03",
        x + width - 16f,
        y + 27f,
        100f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewTradingCalendarRedesignV1.monthTotal(3) >= 0d
            ? PreviewRedesignPrimitivesV1.positiveTone()
            : PreviewRedesignPrimitivesV1.negativeTone());
    String[] weekdays = {"日", "一", "二", "三", "四", "五", "六"};
    float gridX = x + 12f;
    float gridW = width - 24f;
    float cellW = gridW / 7f;
    float headerY = y + 42f;
    for (int index = 0; index < 7; index++) {
      PreviewRedesignPrimitivesV1.textCenter(
          graphics,
          weekdays[index],
          gridX + cellW * (index + 0.5f),
          headerY + 15f,
          cellW - 4f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.SUBTLE);
    }
    float gridY = y + 62f;
    float cellH = 34f;
    for (int day = 1; day <= 31; day++) {
      int index = day - 1;
      int col = index % 7;
      int row = index / 7;
      float cellX = gridX + col * cellW;
      float cellY = gridY + row * cellH;
      double pnl = PreviewTradingCalendarRedesignV1.sampleDailyPnl(3, day);
      boolean filled = pnl != 0d;
      PreviewRedesignPrimitivesV1.panelSoft(
          graphics,
          cellX + 2f,
          cellY + 2f,
          cellW - 4f,
          cellH - 4f,
          filled
              ? (pnl > 0d
                  ? PreviewRedesignPrimitivesV1.positiveSoft()
                  : PreviewRedesignPrimitivesV1.negativeSoft())
              : PreviewRedesignPrimitivesV1.CARD_SOFT,
          day == 26 ? new Color(0x551d4ed8) : null);
      Color tone =
          pnl > 0d
              ? PreviewRedesignPrimitivesV1.positiveTone()
              : pnl < 0d
                  ? PreviewRedesignPrimitivesV1.negativeTone()
                  : PreviewRedesignPrimitivesV1.MUTED;
      PreviewRedesignPrimitivesV1.text(
          graphics,
          Integer.toString(day),
          cellX + 6f,
          cellY + 14f,
          cellW - 12f,
          PreviewRedesignPrimitivesV1.font(11, day == 26),
          day == 26 ? PreviewRedesignPrimitivesV1.ACCENT : tone);
      if (filled) {
        PreviewRedesignPrimitivesV1.textRight(
            graphics,
            Math.abs(pnl) >= 1000d
                ? String.format(Locale.ROOT, "%+.1fK", pnl / 1000d)
                : String.format(Locale.ROOT, "%+d", Math.round(pnl)),
            cellX + cellW - 6f,
            cellY + cellH - 7f,
            cellW - 12f,
            PreviewRedesignPrimitivesV1.font(11, false),
            tone);
      }
    }
    float eventsY = gridY + 6f * cellH + 8f;
    drawCalendarRow(
        graphics,
        x + 16f,
        eventsY,
        width - 32f,
        "今天",
        "收市结算",
        "16:00",
        PreviewRedesignPrimitivesV1.ACCENT);
    drawCalendarRow(
        graphics, x + 16f, eventsY + 38f, width - 32f, "03-31", "月度股息", "预估 +2.40K", gain());
    float buttonY = y + height - 42f;
    float availableHoleH = buttonY - 14f - (eventsY + 76f);
    if (availableHoleH >= 68f) {
      float holeX = x + 22f;
      float holeY = eventsY + 76f;
      float holeW = width - 44f;
      PreviewReadOnlyDataV1.paintPorthole(
          graphics, UiRect.hostBounds(holeX, holeY, holeW, availableHoleH));
    }
    drawButton(
        graphics,
        "打开交易日历",
        x + 16f,
        buttonY,
        width - 32f,
        30f,
        PreviewRedesignPrimitivesV1.ACCENT_SOFT,
        PreviewRedesignPrimitivesV1.ACCENT,
        true);
  }

  private static void drawCalendarRow(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      String date,
      String title,
      String detail,
      Color accent) {
    PreviewRedesignPrimitivesV1.chip(
        graphics, date, x, y, 54f, 25f, new Color(0xfff1f4f8), null, accent, true);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        title,
        x + 66f,
        y + 17f,
        width - 162f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        detail,
        x + width,
        y + 17f,
        100f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
  }

  private static void drawObligationsPanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD_SAND,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "结算待办",
        x + 16f,
        y + 27f,
        100f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    drawKeyValue(
        graphics,
        x + 16f,
        y + 49f,
        width - 32f,
        "订单冻结",
        "12.45K cr",
        PreviewRedesignPrimitivesV1.TEXT);
    drawKeyValue(
        graphics,
        x + 16f,
        y + 77f,
        width - 32f,
        "融资借款",
        "180.00K cr",
        PreviewRedesignPrimitivesV1.TEXT);
    drawKeyValue(
        graphics,
        x + 16f,
        y + 105f,
        width - 32f,
        "应付费用",
        "4.20K cr",
        PreviewRedesignPrimitivesV1.AMBER);
    drawKeyValue(
        graphics, x + 16f, y + 133f, width - 32f, "下次扣费", "明日", PreviewRedesignPrimitivesV1.MUTED);
    float buttonY = y + height - 44f;
    drawButton(
        graphics,
        "偿还负债",
        x + 16f,
        buttonY,
        width - 32f,
        30f,
        PreviewRedesignPrimitivesV1.CARD_SOFT,
        PreviewRedesignPrimitivesV1.ACCENT,
        false);
  }

  private static void drawKeyValue(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      String label,
      String value,
      Color valueColor) {
    PreviewRedesignPrimitivesV1.text(
        graphics,
        label,
        x,
        y + 12f,
        width * 0.52f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        value,
        x + width,
        y + 12f,
        width * 0.46f,
        PreviewRedesignPrimitivesV1.font(12, true),
        valueColor);
    PreviewRedesignPrimitivesV1.hairline(
        graphics, x, y + 21f, x + width, y + 21f, PreviewRedesignPrimitivesV1.LINE_SOFT);
  }

  private static void drawButton(
      Graphics2D graphics,
      String label,
      float x,
      float y,
      float width,
      float height,
      Color fill,
      Color textColor,
      boolean filled) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(fill);
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 12f, 12f));
      g.setColor(filled ? fill : PreviewRedesignPrimitivesV1.LINE);
      g.setStroke(new java.awt.BasicStroke(1f));
      g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, width - 1f, height - 1f, 12f, 12f));
      PreviewRedesignPrimitivesV1.textBox(
          g,
          label,
          x + 6f,
          y,
          width - 12f,
          height,
          PreviewRedesignPrimitivesV1.font(12, true),
          textColor,
          1);
    } finally {
      g.dispose();
    }
  }
}
