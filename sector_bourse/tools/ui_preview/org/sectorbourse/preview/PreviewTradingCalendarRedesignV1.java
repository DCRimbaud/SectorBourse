/*
 * 职责：离屏绘制账户页的交易日历方案，覆盖月历、十二个月年历、金额/百分比切换和选中日详情。
 * 输入/输出：账户工作区逻辑边界输出 Java2D 示意像素；只使用确定性预览样本，不读取游戏、运行时或存档。
 * 边界：仅用于界面评审；顶部翻页和切换控件为静态示意，真实点击、滚动与本地化仍由正式 retained UI 实现。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.preview;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.Locale;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiSemanticToneV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;

/** 交易日历预览：用月历查看每日盈亏，用年历并排查看十二个月的盈亏分布。 */
final class PreviewTradingCalendarRedesignV1 {
  private static final int SAMPLE_YEAR = 206;
  private static final int SAMPLE_MONTH = 3;
  private static final int SAMPLE_TODAY = 26;
  // Starsector 的历法固定为每年 12 个月、每月 30 日；预览不得套用公历 31 日和星期。
  private static final int GAME_MONTHS_PER_YEAR = 12;
  private static final int GAME_DAYS_PER_MONTH = 30;
  private static final int DAY_BLOCK_SIZE = 5;
  private static final int DAY_BLOCK_COUNT = GAME_DAYS_PER_MONTH / DAY_BLOCK_SIZE;
  private static final String SCOPE_PROPERTY = "sxb.preview.accountCalendar";
  private static final String METRIC_PROPERTY = "sxb.preview.calendarMetric";
  private static final double RETURN_BASE = 180_000d;

  private static final Color EMPTY_CELL = new Color(0xfff4f6f8);
  private static final Color NO_DATA_CELL = new Color(0xfff4f6f8);
  private static final Color SUMMARY_CARD = new Color(0xfff4f6f8);
  private static final Color CALENDAR_ACCENT = new Color(0xff37b5ae);
  private static final Color OUTSIDE_TEXT = new Color(0xff78868c);

  private PreviewTradingCalendarRedesignV1() {}

  static boolean isActive() {
    return scope() != null;
  }

  static String scope() {
    String value = System.getProperty(SCOPE_PROPERTY, "").trim().toLowerCase(Locale.ROOT);
    return "month".equals(value) || "year".equals(value) ? value : null;
  }

  static boolean percentMode() {
    return "percent".equalsIgnoreCase(System.getProperty(METRIC_PROPERTY, "amount").trim());
  }

  static ContextHeaderContentV1 contextHeader() {
    boolean year = "year".equals(scope());
    boolean percent = percentMode();
    String period = year ? copy("206 年", "Year 206") : copy("206 年 3 月", "Mar 206");
    String total =
        year
            ? copy(
                "年度累计 " + formatHeadline(yearTotal(), percent),
                "Year P&L " + formatHeadline(yearTotal(), percent))
            : copy(
                "本月累计 " + formatHeadline(monthTotal(SAMPLE_MONTH), percent),
                "Month P&L " + formatHeadline(monthTotal(SAMPLE_MONTH), percent));
    String detail =
        year
            ? copy(
                "206 年 12 个月 · 已记录 " + observedDaysInYear() + " 个交易日",
                "12 months in 206 · " + observedDaysInYear() + " recorded sessions")
            : copy(
                "已实现盈亏 +11.93K · 分红 +2.40K · 费用 -0.62K",
                "Realized P&L +11.93K · Dividends +2.40K · Fees -0.62K");
    String right =
        year
            ? copy(
                "盈利月 "
                    + profitableMonthsInYear()
                    + " / 亏损月 "
                    + lossMonthsInYear()
                    + " · 月度胜率 "
                    + formatWinRate(monthWinRate()),
                profitableMonthsInYear()
                    + " up months / "
                    + lossMonthsInYear()
                    + " down · "
                    + formatWinRate(monthWinRate())
                    + " win")
            : copy(
                "盈利 "
                    + upDaysInMonth(SAMPLE_MONTH)
                    + " 天 / 亏损 "
                    + downDaysInMonth(SAMPLE_MONTH)
                    + " 天 · 胜率 "
                    + formatWinRate(dayWinRate()),
                upDaysInMonth(SAMPLE_MONTH)
                    + " up days / "
                    + downDaysInMonth(SAMPLE_MONTH)
                    + " down · "
                    + formatWinRate(dayWinRate())
                    + " win");
    return ContextHeaderContentV1.builder()
        .leading(copy("交易日历", "Trading Calendar"), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(period, total, ContextHeaderContentV1.ToneV1.ACCENT)
        .detail(detail, ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            right,
            year ? ContextHeaderContentV1.ToneV1.INFO : ContextHeaderContentV1.ToneV1.SUCCESS)
        .build();
  }

  static void drawMain(Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.enableQuality(graphics);
    if ("year".equals(scope())) {
      drawYearView(graphics, x, y, width, height);
    } else {
      drawMonthView(graphics, x, y, width, height);
    }
  }

  static void drawInspector(Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.enableQuality(graphics);
    float pad = 10f;
    float gap = 10f;
    float innerX = x + pad;
    float innerY = y + pad;
    float innerW = Math.max(1f, width - pad * 2f);
    float innerH = Math.max(1f, height - pad * 2f);
    float dayH = Math.max(260f, Math.min(306f, innerH * 0.34f));
    float monthH = Math.max(216f, Math.min(252f, innerH * 0.29f));
    float activityH = Math.max(190f, innerH - dayH - monthH - gap * 2f);
    drawSelectedDayPanel(graphics, innerX, innerY, innerW, dayH);
    drawMonthSummaryPanel(graphics, innerX, innerY + dayH + gap, innerW, monthH);
    drawDayActivityPanel(graphics, innerX, innerY + dayH + monthH + gap * 2f, innerW, activityH);
  }

  private static void drawMonthView(
      Graphics2D graphics, float x, float y, float width, float height) {
    float outerX = x + 8f;
    float outerY = y + 8f;
    float outerW = Math.max(1f, width - 16f);
    float outerH = Math.max(1f, height - 16f);
    float gap = 10f;
    float cardW = Math.max(620f, Math.min(760f, outerW * 0.58f));
    float analyticsW = Math.max(280f, outerW - cardW - gap);
    float cardH = Math.max(500f, Math.min(640f, outerH - 150f));
    float weeklyH = Math.max(124f, outerH - cardH - gap);
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        outerX,
        outerY,
        cardW,
        cardH,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.LINE);
    drawToolbar(graphics, outerX + 12f, outerY + 8f, cardW - 24f, 44f, "month");
    float gridX = outerX + 14f;
    float gridW = cardW - 28f;
    drawDayBlockHeader(graphics, gridX, outerY + 64f, gridW, 24f, false);
    float gridTop = outerY + 92f;
    float gridBottom = outerY + cardH - 14f;
    float cellW = gridW / 6f;
    float cellH = Math.max(52f, (gridBottom - gridTop) / 5f);
    // 30 个游戏日按 6 列 x 5 行顺序排；这只是索引网格，不伪装成不存在的游戏星期。
    for (int day = 1; day <= GAME_DAYS_PER_MONTH; day++) {
      int index = day - 1;
      int col = index % 6;
      int row = index / 6;
      float cellX = gridX + col * cellW;
      float cellY = gridTop + row * cellH;
      boolean observed = hasObservation(SAMPLE_MONTH, day);
      drawMonthCell(
          graphics,
          cellX + 4f,
          cellY + 3f,
          cellW - 8f,
          cellH - 6f,
          day,
          observed,
          observed ? sampleDailyPnl(SAMPLE_MONTH, day) : 0d,
          day == SAMPLE_TODAY);
    }
    drawDayBlockPnlPanel(graphics, outerX, outerY + cardH + gap, cardW, weeklyH);
    float analyticsX = outerX + cardW + gap;
    float analyticsTopH = Math.max(250f, (outerH - gap) * 0.46f);
    drawCumulativePanel(graphics, analyticsX, outerY, analyticsW, analyticsTopH);
    drawDistributionPanel(
        graphics,
        analyticsX,
        outerY + analyticsTopH + gap,
        analyticsW,
        outerH - analyticsTopH - gap);
  }

  private static void drawDayBlockPnlPanel(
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
        copy("五日区间盈亏", "5-day blocks"),
        x + 16f,
        y + 24f,
        150f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        formatSummaryValue(monthTotal(SAMPLE_MONTH)),
        x + width - 16f,
        y + 25f,
        140f,
        PreviewRedesignPrimitivesV1.font(14, true),
        toneForValue(monthTotal(SAMPLE_MONTH)));
    double[] totals = dayBlockTotals();
    double maximumAbsolute = 1d;
    for (double total : totals) {
      maximumAbsolute = Math.max(maximumAbsolute, Math.abs(total));
    }
    int[] upCounts = new int[DAY_BLOCK_COUNT];
    int[] downCounts = new int[DAY_BLOCK_COUNT];
    for (int day = 1; day <= GAME_DAYS_PER_MONTH; day++) {
      if (!hasObservation(SAMPLE_MONTH, day)) {
        continue;
      }
      int block = (day - 1) / DAY_BLOCK_SIZE;
      double pnl = sampleDailyPnl(SAMPLE_MONTH, day);
      if (pnl > 0d) {
        upCounts[block]++;
      } else if (pnl < 0d) {
        downCounts[block]++;
      }
    }
    float gap = 8f;
    float innerW = width - 32f;
    float tileW = (innerW - gap * 5f) / DAY_BLOCK_COUNT;
    float tileY = y + 38f;
    float tileH = Math.max(54f, height - 50f);
    for (int index = 0; index < totals.length; index++) {
      float tileX = x + 16f + index * (tileW + gap);
      PreviewRedesignPrimitivesV1.panelSoft(
          graphics, tileX, tileY, tileW, tileH, PreviewRedesignPrimitivesV1.CARD_SOFT, null);
      Color tone = toneForValue(totals[index]);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          dayBlockLabel(index),
          tileX + 10f,
          tileY + 20f,
          tileW - 20f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.progressBar(
          graphics,
          tileX + 10f,
          tileY + 34f,
          tileW - 20f,
          6f,
          Math.abs(totals[index]) / maximumAbsolute,
          PreviewRedesignPrimitivesV1.LINE_SOFT,
          tone);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          copy(
              upCounts[index] + " 盈 / " + downCounts[index] + " 亏",
              upCounts[index] + " up / " + downCounts[index] + " down"),
          tileX + 10f,
          tileY + tileH - 36f,
          tileW - 20f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          formatCompactValue(totals[index]),
          tileX + 10f,
          tileY + tileH - 16f,
          tileW - 20f,
          PreviewRedesignPrimitivesV1.font(15, true),
          tone);
    }
  }

  private static void drawCumulativePanel(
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
        copy("月度累计盈亏", "Monthly P&L Curve"),
        x + 16f,
        y + 26f,
        190f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        formatCompactValue(monthTotal(SAMPLE_MONTH)),
        x + width - 16f,
        y + 27f,
        130f,
        PreviewRedesignPrimitivesV1.font(18, true),
        toneForValue(monthTotal(SAMPLE_MONTH)));
    double[] cumulative = cumulativeMonth();
    double minimum = 0d;
    double maximum = 0d;
    for (double point : cumulative) {
      minimum = Math.min(minimum, point);
      maximum = Math.max(maximum, point);
    }
    float plotX = x + 20f;
    float plotY = y + 52f;
    float plotW = width - 40f;
    float plotH = Math.max(90f, height - 86f);
    for (int grid = 0; grid <= 3; grid++) {
      float gridY = plotY + plotH * grid / 3f;
      PreviewRedesignPrimitivesV1.hairline(
          graphics, plotX, gridY, plotX + plotW, gridY, PreviewRedesignPrimitivesV1.LINE_SOFT);
    }
    double span = Math.max(1d, maximum - minimum);
    float zeroY = plotY + plotH - (float) ((0d - minimum) / span) * plotH;
    PreviewRedesignPrimitivesV1.hairline(
        graphics, plotX, zeroY, plotX + plotW, zeroY, new Color(0x551f2937));
    Graphics2D chart = (Graphics2D) graphics.create();
    try {
      Path2D.Float line = new Path2D.Float();
      for (int index = 0; index < cumulative.length; index++) {
        float px = plotX + plotW * index / (cumulative.length - 1f);
        float py = plotY + plotH - (float) ((cumulative[index] - minimum) / span) * plotH;
        if (index == 0) {
          line.moveTo(px, py);
        } else {
          line.lineTo(px, py);
        }
      }
      chart.setColor(PreviewRedesignPrimitivesV1.ACCENT);
      chart.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      chart.draw(line);
      float lastX = plotX + plotW;
      float lastY =
          plotY + plotH - (float) ((cumulative[cumulative.length - 1] - minimum) / span) * plotH;
      chart.fill(new RoundRectangle2D.Float(lastX - 4f, lastY - 4f, 8f, 8f, 8f, 8f));
    } finally {
      chart.dispose();
    }
    PreviewRedesignPrimitivesV1.text(
        graphics,
        "01",
        plotX,
        y + height - 14f,
        40f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
    PreviewRedesignPrimitivesV1.textCenter(
        graphics,
        String.format(Locale.ROOT, "%02d", Math.max(1, cumulative.length / 2)),
        plotX + plotW * 0.5f,
        y + height - 14f,
        40f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        String.format(Locale.ROOT, "%02d", Math.max(1, cumulative.length)),
        plotX + plotW,
        y + height - 14f,
        40f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.SUBTLE);
  }

  private static void drawDistributionPanel(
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
        copy("日盈亏分布", "Daily P&L Distribution"),
        x + 16f,
        y + 26f,
        width - 32f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    int[] bins = new int[8];
    for (int day = 1; day <= GAME_DAYS_PER_MONTH; day++) {
      if (!hasObservation(SAMPLE_MONTH, day)) {
        continue;
      }
      double pnl = sampleDailyPnl(SAMPLE_MONTH, day);
      if (pnl == 0d) {
        continue;
      }
      int bin = Math.max(0, Math.min(7, (int) ((pnl + 4_500d) / 9_000d * 8d)));
      bins[bin]++;
    }
    int maxCount = 1;
    for (int count : bins) {
      maxCount = Math.max(maxCount, count);
    }
    float plotX = x + 22f;
    float plotY = y + 54f;
    float plotW = width - 44f;
    float plotH = Math.max(110f, height - 102f);
    float zeroX = plotX + plotW * 0.5f;
    PreviewRedesignPrimitivesV1.hairline(
        graphics, zeroX, plotY, zeroX, plotY + plotH, new Color(0x551f2937));
    float slotW = plotW / bins.length;
    float baseline = plotY + plotH;
    for (int index = 0; index < bins.length; index++) {
      float barH = bins[index] <= 0 ? 0f : Math.max(8f, plotH * bins[index] / (float) maxCount);
      float barX = plotX + index * slotW + slotW * 0.2f;
      Color tone = index < 4 ? negativeTone() : positiveTone();
      if (barH > 0f) {
        Graphics2D bar = (Graphics2D) graphics.create();
        try {
          bar.setColor(tone);
          bar.fill(new RoundRectangle2D.Float(barX, baseline - barH, slotW * 0.6f, barH, 7f, 7f));
        } finally {
          bar.dispose();
        }
        PreviewRedesignPrimitivesV1.textCenter(
            graphics,
            Integer.toString(bins[index]),
            barX + slotW * 0.3f,
            baseline - barH - 5f,
            slotW * 0.8f,
            PreviewRedesignPrimitivesV1.font(11, true),
            tone);
      }
    }
    String[] labels = {"-4.5K", "-2.3K", "0", "+2.3K", "+4.5K"};
    float[] positions = {0f, 0.25f, 0.5f, 0.75f, 1f};
    for (int index = 0; index < labels.length; index++) {
      float labelX = plotX + plotW * positions[index];
      PreviewRedesignPrimitivesV1.textCenter(
          graphics,
          labels[index],
          labelX,
          baseline + 22f,
          70f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.SUBTLE);
    }
  }

  private static void drawMonthCell(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      int day,
      boolean observed,
      double pnl,
      boolean today) {
    boolean directional = observed && pnl != 0d;
    Color fill =
        directional
            ? pnl > 0d ? positiveFill() : negativeFill()
            : observed ? EMPTY_CELL : NO_DATA_CELL;
    Color textTone =
        directional
            ? pnl > 0d ? positiveTone() : negativeTone()
            : observed ? PreviewRedesignPrimitivesV1.TEXT : OUTSIDE_TEXT;
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        x,
        y,
        width,
        height,
        fill,
        directional ? null : PreviewRedesignPrimitivesV1.LINE_SOFT);
    if (today) {
      Graphics2D stroke = (Graphics2D) graphics.create();
      try {
        stroke.setColor(CALENDAR_ACCENT);
        stroke.setStroke(new BasicStroke(2.4f));
        stroke.draw(
            new RoundRectangle2D.Float(
                x + 1f, y + 1f, Math.max(1f, width - 2f), Math.max(1f, height - 2f), 24f, 24f));
      } finally {
        stroke.dispose();
      }
    }
    String dayLabel = today ? copy("今", "Now") : String.format(Locale.ROOT, "%02d", day);
    PreviewRedesignPrimitivesV1.textCenter(
        graphics,
        dayLabel,
        x + width * 0.5f,
        y + Math.min(40f, height * 0.38f),
        width - 14f,
        PreviewRedesignPrimitivesV1.font(today ? 18 : 17, today),
        textTone);
    if (observed) {
      PreviewRedesignPrimitivesV1.textCenter(
          graphics,
          pnl == 0d ? "0" : formatMonthCellValue(pnl),
          x + width * 0.5f,
          y + height - 16f,
          width - 14f,
          PreviewRedesignPrimitivesV1.font(15, true),
          textTone);
    }
  }

  private static void drawYearView(
      Graphics2D graphics, float x, float y, float width, float height) {
    float cardX = x + 8f;
    float cardY = y + 8f;
    float cardW = Math.max(1f, width - 16f);
    float cardH = Math.max(1f, height - 16f);
    PreviewRedesignPrimitivesV1.backdrop(graphics, x, y, width, height);
    drawToolbar(graphics, cardX + 12f, cardY + 8f, cardW - 24f, 44f, "year");

    float summaryX = cardX + 14f;
    float summaryY = cardY + 62f;
    float summaryW = cardW - 28f;
    float summaryH = 54f;
    drawYearSummary(graphics, summaryX, summaryY, summaryW, summaryH);

    float gridTop = summaryY + summaryH + 12f;
    float gridBottom = cardY + cardH - 14f;
    float gap = 8f;
    float monthW = (summaryW - gap * 3f) / 4f;
    float monthH = (gridBottom - gridTop - gap * 2f) / 3f;
    for (int month = 1; month <= 12; month++) {
      int col = (month - 1) % 4;
      int row = (month - 1) / 4;
      drawYearMonthCard(
          graphics,
          summaryX + col * (monthW + gap),
          gridTop + row * (monthH + gap),
          monthW,
          monthH,
          month);
    }
  }

  private static void drawYearSummary(
      Graphics2D graphics, float x, float y, float width, float height) {
    float gap = 8f;
    float cardW = (width - gap * 3f) / 4f;
    String[] labels =
        new String[] {
          copy("年度盈亏", "Year P&L"),
          copy("盈利交易日", "Up sessions"),
          copy("亏损交易日", "Down sessions"),
          copy("月度胜率", "Month win rate")
        };
    String[] values =
        new String[] {
          formatSummaryValue(yearTotal()),
          Integer.toString(upDaysInYear()),
          Integer.toString(downDaysInYear()),
          formatWinRate(monthWinRate())
        };
    Color[] colors =
        new Color[] {
          toneForValue(yearTotal()),
          positiveTone(),
          negativeTone(),
          PreviewRedesignPrimitivesV1.ACCENT
        };
    for (int index = 0; index < 4; index++) {
      float cardX = x + index * (cardW + gap);
      Color fill =
          index == 0
              ? PreviewRedesignPrimitivesV1.CARD_ALT
              : index == 1
                  ? PreviewRedesignPrimitivesV1.CARD_MINT
                  : index == 3
                      ? PreviewRedesignPrimitivesV1.CARD_BLUE
                      : PreviewRedesignPrimitivesV1.CARD;
      PreviewRedesignPrimitivesV1.panelSoft(
          graphics, cardX, y, cardW, height, fill, PreviewRedesignPrimitivesV1.LINE_SOFT);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          labels[index],
          cardX + 12f,
          y + 19f,
          cardW - 24f,
          PreviewRedesignPrimitivesV1.font(12, false),
          PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          values[index],
          cardX + cardW - 12f,
          y + 43f,
          cardW - 24f,
          PreviewRedesignPrimitivesV1.font(20, true),
          colors[index]);
    }
  }

  private static void drawYearMonthCard(
      Graphics2D graphics, float x, float y, float width, float height, int month) {
    boolean selectedMonth = month == SAMPLE_MONTH;
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        x,
        y,
        width,
        height,
        selectedMonth
            ? PreviewRedesignPrimitivesV1.CARD_BLUE
            : month % 2 == 0
                ? PreviewRedesignPrimitivesV1.CARD_ALT
                : PreviewRedesignPrimitivesV1.CARD,
        selectedMonth ? new Color(0x551d4ed8) : PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        monthName(month, false),
        x + 10f,
        y + 21f,
        width * 0.46f,
        PreviewRedesignPrimitivesV1.font(13, true),
        PreviewRedesignPrimitivesV1.TEXT);
    double total = monthTotal(month);
    boolean hasMonthData = observedDaysInMonth(month) > 0;
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        hasMonthData ? formatSummaryValue(total) : "--",
        x + width - 10f,
        y + 21f,
        width * 0.46f,
        PreviewRedesignPrimitivesV1.font(12, true),
        hasMonthData ? toneForValue(total) : OUTSIDE_TEXT);
    drawCompactDayBlockHeader(graphics, x + 6f, y + 27f, width - 12f, 16f);

    float gridX = x + 6f;
    float gridY = y + 44f;
    float gridW = width - 12f;
    float gridH = height - 50f;
    float cellW = gridW / 6f;
    float cellH = gridH / 5f;
    for (int day = 1; day <= GAME_DAYS_PER_MONTH; day++) {
      int index = day - 1;
      int col = index % 6;
      int row = index / 6;
      float cellX = gridX + col * cellW;
      float cellY = gridY + row * cellH;
      boolean observed = hasObservation(month, day);
      drawYearCell(
          graphics,
          cellX + 1f,
          cellY + 1f,
          cellW - 2f,
          cellH - 2f,
          day,
          observed ? sampleDailyPnl(month, day) : 0d,
          observed,
          selectedMonth && day == SAMPLE_TODAY);
    }
  }

  private static void drawYearCell(
      Graphics2D graphics,
      float x,
      float y,
      float width,
      float height,
      int day,
      double pnl,
      boolean observed,
      boolean selected) {
    boolean directional = observed && pnl != 0d;
    Color fill =
        directional
            ? pnl > 0d ? positiveFill() : negativeFill()
            : observed ? EMPTY_CELL : NO_DATA_CELL;
    // 日期固定留在左上角；有交易记录时再在右下角补当日金额或收益率，避免年历只靠底色编码后失去可读数值。
    Color dayTone =
        directional
            ? pnl > 0d ? positiveTone() : negativeTone()
            : observed ? PreviewRedesignPrimitivesV1.TEXT : OUTSIDE_TEXT;
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(fill);
      g.fill(new RoundRectangle2D.Float(x, y, width, height, 8f, 8f));
      if (selected) {
        g.setColor(CALENDAR_ACCENT);
        g.setStroke(new BasicStroke(2f));
        g.draw(new RoundRectangle2D.Float(x + 0.8f, y + 0.8f, width - 1.6f, height - 1.6f, 8f, 8f));
      }
    } finally {
      g.dispose();
    }
    PreviewRedesignPrimitivesV1.text(
        graphics,
        Integer.toString(day),
        x + 4f,
        y + Math.min(12f, height - 4f),
        width - 8f,
        PreviewRedesignPrimitivesV1.font(11, selected),
        dayTone);
    if (observed) {
      // 零值不冒充方向信号；金额与百分比都走同一格内紧凑格式，并由预览截断门禁覆盖中英文最长样本。
      String value = pnl == 0d ? (percentMode() ? "0%" : "0") : formatYearCellValue(pnl);
      Color valueTone = directional ? dayTone : PreviewRedesignPrimitivesV1.TEXT;
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          value,
          x + width - 4f,
          y + height - 4f,
          width - 8f,
          PreviewRedesignPrimitivesV1.font(10, directional),
          valueTone);
    }
  }

  private static void drawToolbar(
      Graphics2D graphics, float x, float y, float width, float height, String scope) {
    float toggleW = 154f;
    PreviewRedesignPrimitivesV1.segmented(
        graphics,
        new String[] {copy("月历", "Month"), copy("年历", "Year")},
        "year".equals(scope) ? 1 : 0,
        x,
        y + 5f,
        toggleW,
        32f);
    float metricW = 192f;
    PreviewRedesignPrimitivesV1.segmented(
        graphics,
        new String[] {copy("金额", "Amount"), copy("百分比", "Percent")},
        percentMode() ? 1 : 0,
        x + width - metricW,
        y + 5f,
        metricW,
        32f);

    float centerX = x + width * 0.5f;
    drawArrowButton(graphics, centerX - 126f, y + 5f, false, true);
    // 当前已经位于最新有数据月份/年份，向右翻页必须禁用，绝不能切到未来空时间段。
    drawArrowButton(graphics, centerX + 104f, y + 5f, true, false);
    String title = "year".equals(scope) ? copy("206 年", "206") : copy("206 年 3 月", "Mar 206");
    PreviewRedesignPrimitivesV1.textCenter(
        graphics,
        title,
        centerX,
        y + 28f,
        168f,
        PreviewRedesignPrimitivesV1.font(21, true),
        PreviewRedesignPrimitivesV1.TEXT);
    drawChevron(graphics, centerX + 72f, y + 21f, false);
  }

  private static void drawArrowButton(
      Graphics2D graphics, float x, float y, boolean right, boolean enabled) {
    PreviewRedesignPrimitivesV1.panelSoft(
        graphics,
        x,
        y,
        30f,
        32f,
        enabled ? PreviewRedesignPrimitivesV1.CARD_SOFT : PreviewRedesignPrimitivesV1.CARD_ALT,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(enabled ? PreviewRedesignPrimitivesV1.ACCENT : OUTSIDE_TEXT);
      g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      float cx = x + 15f;
      float cy = y + 16f;
      Path2D.Float path = new Path2D.Float();
      if (right) {
        path.moveTo(cx - 3f, cy - 5f);
        path.lineTo(cx + 3f, cy);
        path.lineTo(cx - 3f, cy + 5f);
      } else {
        path.moveTo(cx + 3f, cy - 5f);
        path.lineTo(cx - 3f, cy);
        path.lineTo(cx + 3f, cy + 5f);
      }
      g.draw(path);
    } finally {
      g.dispose();
    }
  }

  private static void drawChevron(Graphics2D graphics, float centerX, float centerY, boolean up) {
    Graphics2D g = (Graphics2D) graphics.create();
    try {
      g.setColor(PreviewRedesignPrimitivesV1.MUTED);
      g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      Path2D.Float path = new Path2D.Float();
      if (up) {
        path.moveTo(centerX - 4f, centerY + 2f);
        path.lineTo(centerX, centerY - 2f);
        path.lineTo(centerX + 4f, centerY + 2f);
      } else {
        path.moveTo(centerX - 4f, centerY - 2f);
        path.lineTo(centerX, centerY + 2f);
        path.lineTo(centerX + 4f, centerY - 2f);
      }
      g.draw(path);
    } finally {
      g.dispose();
    }
  }

  private static void drawDayBlockHeader(
      Graphics2D graphics, float x, float y, float width, float height, boolean compact) {
    float cellW = width / 6f;
    for (int index = 0; index < DAY_BLOCK_COUNT; index++) {
      String label = compact ? String.format(Locale.ROOT, "%d", index + 1) : dayBlockLabel(index);
      PreviewRedesignPrimitivesV1.textCenter(
          graphics,
          label,
          x + cellW * (index + 0.5f),
          y + height - 5f,
          cellW - 4f,
          PreviewRedesignPrimitivesV1.font(compact ? 11 : 12, false),
          compact ? PreviewRedesignPrimitivesV1.SUBTLE : PreviewRedesignPrimitivesV1.MUTED);
    }
  }

  private static void drawCompactDayBlockHeader(
      Graphics2D graphics, float x, float y, float width, float height) {
    float cellW = width / 6f;
    for (int index = 0; index < DAY_BLOCK_COUNT; index++) {
      PreviewRedesignPrimitivesV1.textCenter(
          graphics,
          Integer.toString(index + 1),
          x + cellW * (index + 0.5f),
          y + height - 5f,
          cellW - 4f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.SUBTLE);
    }
  }

  private static void drawSelectedDayPanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD,
        PreviewRedesignPrimitivesV1.LINE);
    double pnl = sampleDailyPnl(SAMPLE_MONTH, SAMPLE_TODAY);
    Color tone = toneForValue(pnl);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        copy("选中日期", "Selected Day"),
        x + 16f,
        y + 27f,
        120f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.chip(
        graphics,
        copy("盈利", "Gain"),
        x + width - 76f,
        y + 10f,
        60f,
        23f,
        PreviewRedesignPrimitivesV1.CARD_BLUE,
        null,
        tone,
        true);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        copy("206-03-26 · 第 " + SAMPLE_TODAY + " 个游戏日", "206-03-26 · Day " + SAMPLE_TODAY),
        x + 16f,
        y + 52f,
        width - 32f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        formatHeadline(pnl, percentMode()),
        x + 16f,
        y + 88f,
        width - 32f,
        PreviewRedesignPrimitivesV1.font(26, true),
        tone);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        percentMode()
            ? copy("折合 " + formatAmount(pnl, true), "Equals " + formatAmount(pnl, true))
            : copy("当日收益率 " + formatPercent(pnl, 2), "Daily return " + formatPercent(pnl, 2)),
        x + 16f,
        y + 111f,
        width - 32f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.hairline(
        graphics,
        x + 14f,
        y + 124f,
        x + width - 14f,
        y + 124f,
        PreviewRedesignPrimitivesV1.LINE_SOFT);
    float rowY = y + 134f;
    drawInspectorRow(
        graphics,
        x + 16f,
        rowY,
        width - 32f,
        copy("已实现盈亏", "Realized P&L"),
        formatAmount(pnl, true),
        tone);
    drawInspectorRow(
        graphics,
        x + 16f,
        rowY + 31f,
        width - 32f,
        copy("股息收入", "Dividend income"),
        "+184.00",
        positiveTone());
    drawInspectorRow(
        graphics,
        x + 16f,
        rowY + 62f,
        width - 32f,
        copy("费用与借券", "Fees & borrow"),
        "-460.00",
        negativeTone());
    drawInspectorRow(
        graphics,
        x + 16f,
        rowY + 93f,
        width - 32f,
        copy("成交笔数", "Fills"),
        copy("4 笔", "4 fills"),
        PreviewRedesignPrimitivesV1.TEXT);
  }

  private static void drawMonthSummaryPanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics, x, y, width, height, SUMMARY_CARD, PreviewRedesignPrimitivesV1.LINE_SOFT);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        copy("月度摘要", "Month Summary"),
        x + 16f,
        y + 27f,
        130f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        formatSummaryValue(monthTotal(SAMPLE_MONTH)),
        x + width - 16f,
        y + 29f,
        120f,
        PreviewRedesignPrimitivesV1.font(18, true),
        toneForValue(monthTotal(SAMPLE_MONTH)));
    PreviewRedesignPrimitivesV1.text(
        graphics,
        copy("月度胜率", "Win rate"),
        x + 16f,
        y + 61f,
        110f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        formatWinRate(dayWinRate()),
        x + width - 16f,
        y + 61f,
        90f,
        PreviewRedesignPrimitivesV1.font(12, true),
        PreviewRedesignPrimitivesV1.ACCENT);
    PreviewRedesignPrimitivesV1.progressBar(
        graphics,
        x + 16f,
        y + 69f,
        width - 32f,
        7f,
        dayWinRate(),
        PreviewRedesignPrimitivesV1.LINE_SOFT,
        PreviewRedesignPrimitivesV1.ACCENT);
    float rowY = y + 88f;
    drawInspectorRow(
        graphics,
        x + 16f,
        rowY,
        width - 32f,
        copy("盈利日", "Up days"),
        copy(upDaysInMonth(SAMPLE_MONTH) + " 天", upDaysInMonth(SAMPLE_MONTH) + " days"),
        positiveTone());
    drawInspectorRow(
        graphics,
        x + 16f,
        rowY + 30f,
        width - 32f,
        copy("亏损日", "Down days"),
        copy(downDaysInMonth(SAMPLE_MONTH) + " 天", downDaysInMonth(SAMPLE_MONTH) + " days"),
        negativeTone());
    drawInspectorRow(
        graphics,
        x + 16f,
        rowY + 60f,
        width - 32f,
        copy("最佳单日", "Best day"),
        formatAmount(bestDailyPnlInMonth(SAMPLE_MONTH), true),
        toneForValue(bestDailyPnlInMonth(SAMPLE_MONTH)));
    drawInspectorRow(
        graphics,
        x + 16f,
        rowY + 90f,
        width - 32f,
        copy("最差单日", "Worst day"),
        formatAmount(worstDailyPnlInMonth(SAMPLE_MONTH), true),
        toneForValue(worstDailyPnlInMonth(SAMPLE_MONTH)));
  }

  private static void drawDayActivityPanel(
      Graphics2D graphics, float x, float y, float width, float height) {
    PreviewRedesignPrimitivesV1.panel(
        graphics,
        x,
        y,
        width,
        height,
        PreviewRedesignPrimitivesV1.CARD_MINT,
        PreviewRedesignPrimitivesV1.LINE);
    PreviewRedesignPrimitivesV1.text(
        graphics,
        copy("当日动态", "Day Activity"),
        x + 16f,
        y + 27f,
        130f,
        PreviewRedesignPrimitivesV1.font(14, true),
        PreviewRedesignPrimitivesV1.TEXT);
    String[][] rows = {
      {"09:40", copy("平仓 天工集团", "Close Tiangong Group"), "+2.84K", "+"},
      {"13:15", copy("减仓 奥雷利安工业", "Reduce Aurelian Industries"), "+1.61K", "+"},
      {"16:00", copy("月度股息入账", "Monthly dividend posted"), "+184.00", "+"},
      {"16:00", copy("费用与借券", "Fees and borrow charge"), "-460.00", "-"}
    };
    float lineX = x + 26f;
    float top = y + 44f;
    float step = Math.max(36f, Math.min(72f, (height - 92f) / 3f));
    PreviewRedesignPrimitivesV1.hairline(
        graphics,
        lineX,
        top + 8f,
        lineX,
        Math.min(y + height - 18f, top + step * 3f + 10f),
        PreviewRedesignPrimitivesV1.LINE);
    for (int index = 0; index < rows.length; index++) {
      float rowY = top + index * step;
      boolean positive = "+".equals(rows[index][3]);
      Color tone = positive ? positiveTone() : negativeTone();
      Graphics2D dot = (Graphics2D) graphics.create();
      try {
        dot.setColor(tone);
        dot.fill(new RoundRectangle2D.Float(lineX - 4f, rowY + 6f, 8f, 8f, 8f, 8f));
      } finally {
        dot.dispose();
      }
      PreviewRedesignPrimitivesV1.text(
          graphics,
          rows[index][0],
          x + 38f,
          rowY + 16f,
          48f,
          PreviewRedesignPrimitivesV1.font(11, false),
          PreviewRedesignPrimitivesV1.MUTED);
      PreviewRedesignPrimitivesV1.text(
          graphics,
          rows[index][1],
          x + 92f,
          rowY + 16f,
          width - 176f,
          PreviewRedesignPrimitivesV1.font(12, false),
          PreviewRedesignPrimitivesV1.TEXT);
      PreviewRedesignPrimitivesV1.textRight(
          graphics,
          rows[index][2],
          x + width - 16f,
          rowY + 16f,
          86f,
          PreviewRedesignPrimitivesV1.font(12, true),
          tone);
    }
    float legendY = y + height - 15f;
    PreviewRedesignPrimitivesV1.progressBar(
        graphics, x + 16f, legendY - 7f, 8f, 8f, 1d, positiveTone(), positiveTone());
    PreviewRedesignPrimitivesV1.text(
        graphics,
        copy("盈利", "Gain"),
        x + 30f,
        legendY,
        52f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.progressBar(
        graphics, x + 90f, legendY - 7f, 8f, 8f, 1d, negativeTone(), negativeTone());
    PreviewRedesignPrimitivesV1.text(
        graphics,
        copy("亏损", "Loss"),
        x + 104f,
        legendY,
        58f,
        PreviewRedesignPrimitivesV1.font(11, false),
        PreviewRedesignPrimitivesV1.MUTED);
  }

  private static void drawInspectorRow(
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
        y + 14f,
        width - 114f,
        PreviewRedesignPrimitivesV1.font(12, false),
        PreviewRedesignPrimitivesV1.MUTED);
    PreviewRedesignPrimitivesV1.textRight(
        graphics,
        value,
        x + width,
        y + 14f,
        104f,
        PreviewRedesignPrimitivesV1.font(12, true),
        valueColor);
    PreviewRedesignPrimitivesV1.hairline(
        graphics, x, y + 25f, x + width, y + 25f, PreviewRedesignPrimitivesV1.LINE_SOFT);
  }

  private static double[] dayBlockTotals() {
    double[] totals = new double[DAY_BLOCK_COUNT];
    for (int day = 1; day <= GAME_DAYS_PER_MONTH; day++) {
      if (!hasObservation(SAMPLE_MONTH, day)) {
        continue;
      }
      int block = (day - 1) / DAY_BLOCK_SIZE;
      totals[block] += sampleDailyPnl(SAMPLE_MONTH, day);
    }
    return totals;
  }

  private static double[] cumulativeMonth() {
    int days = observedDaysInMonth(SAMPLE_MONTH);
    double[] cumulative = new double[days];
    double sum = 0d;
    for (int index = 0; index < days; index++) {
      sum += sampleDailyPnl(SAMPLE_MONTH, index + 1);
      cumulative[index] = sum;
    }
    return cumulative;
  }

  private static String formatCompactValue(double value) {
    if (Math.abs(value) >= 1_000d) {
      return String.format(Locale.ROOT, "%+.1fK", value / 1_000d);
    }
    return String.format(Locale.ROOT, "%+d", Math.round(value));
  }

  static double sampleDailyPnl(int month, int day) {
    if (!hasObservation(month, day)) {
      return 0d;
    }
    if (month == SAMPLE_MONTH && day == SAMPLE_TODAY) {
      return 4_170d;
    }
    long state = (SAMPLE_YEAR * 1_000_003L) ^ (month * 97_409L) ^ (day * 10_007L);
    state ^= state << 13;
    state ^= state >>> 7;
    state ^= state << 17;
    int bucket = Math.floorMod(state, 100);
    if (bucket < 7) {
      return 0d;
    }
    long magnitudeSeed = state >>> 11;
    double magnitude = 360d + Math.floorMod(magnitudeSeed, 4_300);
    boolean profit = Math.floorMod(state >>> 23, 100) < 58;
    return profit ? magnitude : -magnitude;
  }

  static double monthTotal(int month) {
    double total = 0d;
    for (int day = 1; day <= GAME_DAYS_PER_MONTH; day++) {
      if (!hasObservation(month, day)) {
        continue;
      }
      total += sampleDailyPnl(month, day);
    }
    return total;
  }

  static double yearTotal() {
    double total = 0d;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      total += monthTotal(month);
    }
    return total;
  }

  private static int daysInMonth(int month) {
    if (month < 1 || month > GAME_MONTHS_PER_YEAR) {
      throw new IllegalArgumentException("month out of range: " + month);
    }
    // Starsector 历法每个月恒为 30 日，不能借用 java.time 的公历月份长度。
    return GAME_DAYS_PER_MONTH;
  }

  private static boolean hasObservation(int month, int day) {
    if (month < 1 || month > GAME_MONTHS_PER_YEAR || day < 1 || day > GAME_DAYS_PER_MONTH) {
      return false;
    }
    if (month < SAMPLE_MONTH) {
      return true;
    }
    return month == SAMPLE_MONTH && day <= SAMPLE_TODAY;
  }

  private static int observedDaysInMonth(int month) {
    int count = 0;
    for (int day = 1; day <= GAME_DAYS_PER_MONTH; day++) {
      if (hasObservation(month, day)) {
        count++;
      }
    }
    return count;
  }

  private static int observedDaysInYear() {
    int count = 0;
    for (int month = 1; month <= GAME_MONTHS_PER_YEAR; month++) {
      count += observedDaysInMonth(month);
    }
    return count;
  }

  private static int upDaysInMonth(int month) {
    int count = 0;
    for (int day = 1; day <= GAME_DAYS_PER_MONTH; day++) {
      if (hasObservation(month, day) && sampleDailyPnl(month, day) > 0d) {
        count++;
      }
    }
    return count;
  }

  private static int downDaysInMonth(int month) {
    int count = 0;
    for (int day = 1; day <= GAME_DAYS_PER_MONTH; day++) {
      if (hasObservation(month, day) && sampleDailyPnl(month, day) < 0d) {
        count++;
      }
    }
    return count;
  }

  private static int upDaysInYear() {
    int count = 0;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      count += upDaysInMonth(month);
    }
    return count;
  }

  private static int downDaysInYear() {
    int count = 0;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      count += downDaysInMonth(month);
    }
    return count;
  }

  private static double dayWinRate() {
    int up = upDaysInMonth(SAMPLE_MONTH);
    int total = up + downDaysInMonth(SAMPLE_MONTH);
    return total <= 0 ? 0d : up / (double) total;
  }

  private static double monthWinRate() {
    int decidedMonths = 0;
    int profitableMonths = 0;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      double total = monthTotal(month);
      if (total == 0d) {
        continue;
      }
      decidedMonths++;
      if (total > 0d) {
        profitableMonths++;
      }
    }
    return decidedMonths <= 0 ? 0d : profitableMonths / (double) decidedMonths;
  }

  private static int profitableMonthsInYear() {
    int count = 0;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      if (monthTotal(month) > 0d) {
        count++;
      }
    }
    return count;
  }

  private static int lossMonthsInYear() {
    int count = 0;
    for (int month = 1; month <= SAMPLE_MONTH; month++) {
      if (monthTotal(month) < 0d) {
        count++;
      }
    }
    return count;
  }

  private static double bestDailyPnlInMonth(int month) {
    double best = 0d;
    for (int day = 1; day <= GAME_DAYS_PER_MONTH; day++) {
      if (hasObservation(month, day)) {
        best = Math.max(best, sampleDailyPnl(month, day));
      }
    }
    return best;
  }

  private static double worstDailyPnlInMonth(int month) {
    double worst = 0d;
    for (int day = 1; day <= GAME_DAYS_PER_MONTH; day++) {
      if (hasObservation(month, day)) {
        worst = Math.min(worst, sampleDailyPnl(month, day));
      }
    }
    return worst;
  }

  private static String dayBlockLabel(int index) {
    int first = index * DAY_BLOCK_SIZE + 1;
    int last = first + DAY_BLOCK_SIZE - 1;
    return String.format(Locale.ROOT, "%02d-%02d", first, last);
  }

  private static String formatWinRate(double ratio) {
    return String.format(Locale.ROOT, "%.1f%%", Math.max(0d, Math.min(1d, ratio)) * 100d);
  }

  private static String monthName(int month, boolean full) {
    String[] zh = {"1月", "2月", "3月", "4月", "5月", "6月", "7月", "8月", "9月", "10月", "11月", "12月"};
    String[] enShort = {
      "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    };
    String[] enFull = {
      "January", "February", "March", "April", "May", "June",
      "July", "August", "September", "October", "November", "December"
    };
    if (PreviewCopyV1.english()) {
      return (full ? enFull : enShort)[month - 1];
    }
    return zh[month - 1];
  }

  private static String formatMonthCellValue(double pnl) {
    if (percentMode()) {
      return formatPercent(pnl, 2);
    }
    return String.format(Locale.ROOT, "%+d", Math.round(pnl));
  }

  private static String formatYearCellValue(double pnl) {
    if (percentMode()) {
      return formatPercent(pnl, 1);
    }
    double absolute = Math.abs(pnl);
    if (absolute >= 1_000d) {
      return String.format(Locale.ROOT, "%+.1fK", pnl / 1_000d);
    }
    return String.format(Locale.ROOT, "%+d", Math.round(pnl));
  }

  private static String formatHeadline(double pnl, boolean percent) {
    return percent ? formatPercent(pnl, 2) : formatAmount(pnl, true);
  }

  private static String formatSummaryValue(double pnl) {
    if (percentMode()) {
      return formatPercent(pnl, 1);
    }
    double absolute = Math.abs(pnl);
    if (absolute >= 1_000d) {
      return String.format(Locale.ROOT, "%+.1fK cr", pnl / 1_000d);
    }
    return String.format(Locale.ROOT, "%+d cr", Math.round(pnl));
  }

  private static String formatAmount(double pnl, boolean currency) {
    double absolute = Math.abs(pnl);
    String value =
        absolute >= 1_000d
            ? String.format(Locale.ROOT, "%+.2fK", pnl / 1_000d)
            : String.format(Locale.ROOT, "%+d", Math.round(pnl));
    return currency ? value + " cr" : value;
  }

  private static String formatPercent(double pnl, int decimals) {
    double percent = pnl / RETURN_BASE * 100d;
    return String.format(Locale.ROOT, "%+." + decimals + "f%%", percent);
  }

  /** 方向语义完全沿用已激活的 UiTheme，因此 LunaLib 显式覆盖优先于语言自动规则。 */
  private static Color positiveTone() {
    return new Color(UiTheme.defaults().colors().positive(), true);
  }

  private static Color negativeTone() {
    return new Color(UiTheme.defaults().colors().negative(), true);
  }

  private static Color positiveFill() {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    return new Color(colors.directionalSoftFill(UiSemanticToneV1.POSITIVE), true);
  }

  private static Color negativeFill() {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    return new Color(colors.directionalSoftFill(UiSemanticToneV1.NEGATIVE), true);
  }

  private static Color toneForValue(double value) {
    return value >= 0d ? positiveTone() : negativeTone();
  }

  private static String copy(String zhHans, String enUs) {
    return PreviewCopyV1.english() ? enUs : zhHans;
  }
}
