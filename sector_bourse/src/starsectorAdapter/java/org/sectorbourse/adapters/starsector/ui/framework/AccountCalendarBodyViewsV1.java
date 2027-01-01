/*
 * 职责：在 retained 树中绘制交易日历的月历与年历正文，并提供日格点击命中。
 * 输入/输出：AccountCalendarContentV1.MonthV1/YearV1 输出自有绘图节点与输入；
 * 不变量：游戏历固定 12 月、每月 30 日；所有日格不超过 1..30，图表与命中使用同一网格几何。
 * 边界：不读取游戏时钟、不计算账本，仅消费预格式化内容和当前主题。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 月历和年历正文节点；两者只在生产 retained 页面中构造一次。 */
final class AccountCalendarBodyViewsV1 {
  private AccountCalendarBodyViewsV1() {}

  private static int readableTone(
      UiTheme.Colors colors, UiSemanticToneV1 tone, int backgroundArgb) {
    return tone.isDirectional()
        ? colors.directionalText(tone, backgroundArgb)
        : colors.readableText(tone.argb(colors), backgroundArgb);
  }

  private static void paintCell(
      UiRenderContext context,
      UiRect rect,
      AccountCalendarContentV1.CellV1 cell,
      AccountDashboardUiSupportV1.PreparedText day,
      AccountDashboardUiSupportV1.PreparedText value,
      boolean compact) {
    if (!rect.isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    boolean directional = cell.observed() && cell.tone().isDirectional();
    int fill;
    if (directional) {
      fill = colors.directionalSoftFill(cell.tone());
    } else if (cell.observed()) {
      fill = colors.surfaceAlternate();
    } else {
      fill = AccountDashboardUiSupportV1.panelSurface(colors);
    }
    float armorRadius = compact ? 5f : 11f;
    UiRoundedGlassPaintV1.fillArmor(context, rect, fill, 0.98f, armorRadius);
    UiRoundedGlassPaintV1.outlineArmor(
        context,
        rect,
        cell.selected() ? colors.focus() : colors.border(),
        cell.selected() ? 0.96f : 0.28f,
        cell.selected() ? 2f : 1f,
        armorRadius);
    int dayColor;
    int valueColor;
    if (!cell.observed()) {
      dayColor = colors.readableText(colors.mutedText(), fill);
      valueColor = dayColor;
    } else if (directional) {
      dayColor = colors.directionalText(cell.tone(), fill);
      valueColor = dayColor;
    } else {
      dayColor = colors.readableText(cell.tone().argb(colors), fill);
      valueColor = dayColor;
    }
    if (compact) {
      day.draw(
          context,
          rect.x() + 3f,
          rect.y() + 1f,
          Math.max(1f, rect.width() - 6f),
          Math.max(10f, rect.height() * 0.42f),
          dayColor,
          cell.enabled() ? 1f : 0.64f);
      if (cell.observed() && !cell.valueLabel().isEmpty()) {
        value.draw(
            context,
            rect.x() + 2f,
            rect.y() + rect.height() * 0.43f,
            Math.max(1f, rect.width() - 4f),
            Math.max(10f, rect.height() * 0.52f),
            valueColor,
            cell.enabled() ? 1f : 0.64f);
      }
    } else {
      day.draw(
          context,
          rect.x() + 6f,
          rect.y() + rect.height() * 0.12f,
          Math.max(1f, rect.width() - 12f),
          Math.max(18f, rect.height() * 0.36f),
          dayColor,
          cell.enabled() ? 1f : 0.64f);
      if (cell.observed() && !cell.valueLabel().isEmpty()) {
        value.draw(
            context,
            rect.x() + 6f,
            rect.bottom() - 25f,
            Math.max(1f, rect.width() - 12f),
            21f,
            valueColor,
            cell.enabled() ? 1f : 0.64f);
      }
    }
  }

  static final class MonthBody extends UiNode {
    private static final int COLUMNS = 6;
    private static final int ROWS = 5;
    private final AccountCalendarContentV1.MonthV1 content;
    private final AccountDashboardUiSupportV1.PreparedText[] blockHeaders =
        new AccountDashboardUiSupportV1.PreparedText[6];
    private final AccountDashboardUiSupportV1.PreparedText[] dayLabels =
        new AccountDashboardUiSupportV1.PreparedText[30];
    private final AccountDashboardUiSupportV1.PreparedText[] valueLabels =
        new AccountDashboardUiSupportV1.PreparedText[30];
    private final DayBlockTexts[] blockTexts = new DayBlockTexts[6];
    private final AccountDashboardUiSupportV1.PreparedText chartTitle;
    private final AccountDashboardUiSupportV1.PreparedText chartHeadline;
    private final AccountDashboardUiSupportV1.PreparedText axisStart;
    private final AccountDashboardUiSupportV1.PreparedText axisMiddle;
    private final AccountDashboardUiSupportV1.PreparedText axisEnd;
    private final AccountDashboardUiSupportV1.PreparedText distributionTitle;
    private final List<AccountDashboardUiSupportV1.PreparedText> distributionCounts =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
    private final List<AccountDashboardUiSupportV1.PreparedText> distributionLabels =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
    private UiRect leftCardRect = UiRect.EMPTY;
    private UiRect gridRect = UiRect.EMPTY;
    private UiRect dayBlockRect = UiRect.EMPTY;
    private UiRect cumulativeRect = UiRect.EMPTY;
    private UiRect distributionRect = UiRect.EMPTY;
    private UiRect cumulativePlot = UiRect.EMPTY;
    private UiRect distributionPlot = UiRect.EMPTY;
    private float cellWidth;
    private float cellHeight;

    MonthBody(AccountCalendarContentV1.MonthV1 content) {
      super(UiStyle.of().fillWidth(true).fillHeight(true));
      this.content = Objects.requireNonNull(content, "month content");
      for (int index = 0; index < 6; index++) {
        blockHeaders[index] =
            AccountDashboardUiSupportV1.center(content.dayBlockHeaders().get(index), "default", 13);
        AccountCalendarContentV1.DayBlockV1 block = content.dayBlocks().get(index);
        blockTexts[index] =
            new DayBlockTexts(
                AccountDashboardUiSupportV1.left(block.label(), "default", 13),
                AccountDashboardUiSupportV1.left(block.detail(), "default", 13),
                AccountDashboardUiSupportV1.left(block.value(), "insignia15LTaa", 18));
      }
      for (int index = 0; index < 30; index++) {
        AccountCalendarContentV1.CellV1 cell = content.days().get(index);
        dayLabels[index] =
            AccountDashboardUiSupportV1.center(
                cell.dayLabel(),
                cell.selected() ? "insignia15LTaa" : "default",
                cell.selected() ? 24 : 22);
        valueLabels[index] =
            AccountDashboardUiSupportV1.center(cell.valueLabel(), "insignia15LTaa", 19);
      }
      chartTitle =
          AccountDashboardUiSupportV1.left(content.cumulative().title(), "insignia15LTaa", 17);
      chartHeadline =
          AccountDashboardUiSupportV1.right(content.cumulative().headline(), "insignia15LTaa", 21);
      axisStart = AccountDashboardUiSupportV1.left(content.cumulative().axisStart(), "default", 13);
      axisMiddle =
          AccountDashboardUiSupportV1.center(content.cumulative().axisMiddle(), "default", 13);
      axisEnd = AccountDashboardUiSupportV1.right(content.cumulative().axisEnd(), "default", 13);
      distributionTitle =
          AccountDashboardUiSupportV1.left(content.distribution().title(), "insignia15LTaa", 17);
      for (AccountCalendarContentV1.DistributionBarV1 bar : content.distribution().bars()) {
        distributionCounts.add(
            AccountDashboardUiSupportV1.center(
                Integer.toString(bar.count()), "insignia15LTaa", 13));
        distributionLabels.add(AccountDashboardUiSupportV1.center(bar.label(), "default", 12));
      }
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 1000, 800);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      float outerWidth = Math.max(1f, assignedBounds.width());
      float outerHeight = Math.max(1f, assignedBounds.height());
      float gap = 10f;
      float leftWidth = Math.max(320f, Math.min(760f, Math.max(360f, outerWidth * 0.58f)));
      leftWidth = Math.min(leftWidth, Math.max(300f, outerWidth - gap - 220f));
      float leftHeight =
          outerHeight < 620f
              ? Math.max(260f, outerHeight - 126f)
              : Math.max(500f, Math.min(640f, outerHeight - 150f));
      // 日历下方日结卡需要稳定的三行文字、进度条和底部金额空间；先为它保留 132px，
      // 再把剩余高度分给月历网格，避免矮视口把卡片压到无法容纳真实字体行高。
      leftHeight = Math.min(leftHeight, Math.max(220f, outerHeight - gap - 132f));
      leftHeight = Math.min(leftHeight, Math.max(220f, outerHeight - gap - 100f));
      leftCardRect = UiRect.of(assignedBounds.x(), assignedBounds.y(), leftWidth, leftHeight);
      gridRect =
          UiRect.of(
              leftCardRect.x() + 14f,
              leftCardRect.y() + 92f,
              Math.max(1f, leftCardRect.width() - 28f),
              Math.max(1f, leftCardRect.height() - 106f));
      cellWidth = gridRect.width() / COLUMNS;
      cellHeight = gridRect.height() / ROWS;
      dayBlockRect =
          UiRect.of(
              assignedBounds.x(),
              leftCardRect.bottom() + gap,
              leftWidth,
              Math.max(90f, outerHeight - leftHeight - gap));
      float analyticsX = assignedBounds.x() + leftWidth + gap;
      float analyticsWidth = Math.max(1f, outerWidth - leftWidth - gap);
      float cumulativeHeight = Math.max(160f, (outerHeight - gap) * 0.46f);
      cumulativeRect = UiRect.of(analyticsX, assignedBounds.y(), analyticsWidth, cumulativeHeight);
      distributionRect =
          UiRect.of(
              analyticsX,
              cumulativeRect.bottom() + gap,
              analyticsWidth,
              Math.max(120f, outerHeight - cumulativeHeight - gap));
      cumulativePlot =
          UiRect.of(
              cumulativeRect.x() + 20f,
              cumulativeRect.y() + 52f,
              Math.max(1f, cumulativeRect.width() - 40f),
              Math.max(70f, cumulativeRect.height() - 86f));
      distributionPlot =
          UiRect.of(
              distributionRect.x() + 22f,
              distributionRect.y() + 54f,
              Math.max(1f, distributionRect.width() - 44f),
              Math.max(80f, distributionRect.height() - 98f));
      for (int index = 0; index < 6; index++) {
        blockHeaders[index].layout(Math.max(1, Math.round(cellWidth - 4f)), context);
        DayBlockTexts block = blockTexts[index];
        float blockWidth = Math.max(48f, (dayBlockRect.width() - 32f - 8f * 5f) / 6f);
        int textWidth = Math.max(1, Math.round(blockWidth - 20f));
        block.label.layout(textWidth, context);
        block.detail.layout(textWidth, context);
        block.value.layout(textWidth, context);
      }
      int cellTextWidth = Math.max(1, Math.round(cellWidth - 12f));
      for (int index = 0; index < 30; index++) {
        dayLabels[index].layout(cellTextWidth, context);
        valueLabels[index].layout(cellTextWidth, context);
      }
      chartTitle.layout(Math.max(60, Math.round(cumulativeRect.width() * 0.55f)), context);
      chartHeadline.layout(
          Math.min(150, Math.max(80, Math.round(cumulativeRect.width() * 0.32f))), context);
      axisStart.layout(46, context);
      axisMiddle.layout(46, context);
      axisEnd.layout(46, context);
      distributionTitle.layout(Math.max(60, Math.round(distributionRect.width() - 32f)), context);
      float slot = distributionPlot.width() / Math.max(1, distributionCounts.size());
      for (int index = 0; index < distributionCounts.size(); index++) {
        distributionCounts.get(index).layout(Math.max(1, Math.round(slot)), context);
        distributionLabels.get(index).layout(Math.max(1, Math.round(slot * 2f)), context);
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      AccountDashboardUiSupportV1.paintPanel(context, bounds(), 11f, false);
      AccountDashboardUiSupportV1.paintPanel(context, leftCardRect, 11f, true);
      paintChartCards(context, colors);
      paintDayBlocks(context, colors);
      float headerY = leftCardRect.y() + 64f;
      for (int index = 0; index < 6; index++) {
        blockHeaders[index].draw(
            context,
            gridRect.x() + index * cellWidth,
            headerY,
            Math.max(1f, cellWidth - 4f),
            24f,
            colors.mutedText(),
            1f);
      }
      for (int index = 0; index < 30; index++) {
        int column = index % COLUMNS;
        int row = index / COLUMNS;
        UiRect cellRect =
            UiRect.of(
                gridRect.x() + column * cellWidth + 3f,
                gridRect.y() + row * cellHeight + 3f,
                Math.max(1f, cellWidth - 6f),
                Math.max(1f, cellHeight - 6f));
        paintCell(
            context,
            cellRect,
            content.days().get(index),
            dayLabels[index],
            valueLabels[index],
            false);
      }
    }

    private void paintChartCards(UiRenderContext context, UiTheme.Colors colors) {
      AccountDashboardUiSupportV1.paintPanel(context, cumulativeRect, 11f, true);
      AccountDashboardUiSupportV1.paintPanel(context, distributionRect, 11f, false);
      chartTitle.draw(
          context,
          cumulativeRect.x() + 16f,
          cumulativeRect.y() + 7f,
          Math.max(60f, cumulativeRect.width() * 0.55f),
          24f,
          colors.text(),
          1f);
      chartHeadline.draw(
          context,
          cumulativeRect.right()
              - 16f
              - Math.min(150f, Math.max(80f, cumulativeRect.width() * 0.32f)),
          cumulativeRect.y() + 5f,
          Math.min(150f, Math.max(80f, cumulativeRect.width() * 0.32f)),
          27f,
          readableTone(colors, content.cumulative().headlineTone(), colors.surface()),
          1f);
      for (int grid = 0; grid <= 3; grid++) {
        float gridY = cumulativePlot.y() + cumulativePlot.height() * grid / 3f;
        AccountDashboardUiSupportV1.hairline(
            context, cumulativePlot.x(), gridY, cumulativePlot.right(), false);
      }
      List<Float> points = content.cumulative().points();
      float minimum = 0f;
      float maximum = 0f;
      for (Float point : points) {
        minimum = Math.min(minimum, point.floatValue());
        maximum = Math.max(maximum, point.floatValue());
      }
      float span = Math.max(0.0001f, maximum - minimum);
      float zeroY = cumulativePlot.bottom() - ((0f - minimum) / span) * cumulativePlot.height();
      AccountDashboardUiSupportV1.hairline(
          context, cumulativePlot.x(), zeroY, cumulativePlot.right(), true);
      List<UiRenderContext.LineSegment> segments = new ArrayList<UiRenderContext.LineSegment>();
      float previousX = cumulativePlot.x();
      float previousY = cumulativePlot.bottom();
      float lastX = previousX;
      float lastY = previousY;
      for (int index = 0; index < points.size(); index++) {
        float x =
            cumulativePlot.x() + cumulativePlot.width() * index / Math.max(1, points.size() - 1);
        float y =
            cumulativePlot.bottom()
                - ((points.get(index).floatValue() - minimum) / span) * cumulativePlot.height();
        if (index > 0) {
          segments.add(new UiRenderContext.LineSegment(previousX, previousY, x, y));
        }
        previousX = x;
        previousY = y;
        lastX = x;
        lastY = y;
      }
      context.drawLines(segments, colors.focus(), 2.2f, 0.96f);
      UiRoundedGlassPaintV1.fill(
          context, UiRect.of(lastX - 4f, lastY - 4f, 8f, 8f), colors.focus(), 1f, 4f);
      float axisY = cumulativeRect.bottom() - 19f;
      axisStart.draw(context, cumulativePlot.x(), axisY, 46f, 15f, colors.mutedText(), 1f);
      axisMiddle.draw(
          context,
          cumulativePlot.x() + cumulativePlot.width() * 0.5f - 23f,
          axisY,
          46f,
          15f,
          colors.mutedText(),
          1f);
      axisEnd.draw(context, cumulativePlot.right() - 46f, axisY, 46f, 15f, colors.mutedText(), 1f);

      distributionTitle.draw(
          context,
          distributionRect.x() + 16f,
          distributionRect.y() + 7f,
          Math.max(60f, distributionRect.width() - 32f),
          24f,
          colors.text(),
          1f);
      float zeroX = distributionPlot.x() + distributionPlot.width() * 0.5f;
      context.fill(
          UiRect.of(zeroX, distributionPlot.y(), 1f, distributionPlot.height()),
          colors.text(),
          0.24f);
      int maximumCount = 1;
      for (AccountCalendarContentV1.DistributionBarV1 bar : content.distribution().bars()) {
        maximumCount = Math.max(maximumCount, bar.count());
      }
      float slot = distributionPlot.width() / content.distribution().bars().size();
      int barCount = content.distribution().bars().size();
      // 偶数槽位隔一个画一个标签；若末槽是奇数槽，则额外显示末槽并跳过紧邻的倒数第二槽，
      // 否则两个 2×slot 宽标签会直接叠在一起。奇数条数据本身已由偶数槽覆盖末槽。
      boolean labelOddLastSlot = barCount > 1 && (barCount - 1) % 2 != 0;
      for (int index = 0; index < content.distribution().bars().size(); index++) {
        AccountCalendarContentV1.DistributionBarV1 bar = content.distribution().bars().get(index);
        if (bar.count() <= 0) {
          continue;
        }
        float barHeight =
            Math.max(6f, distributionPlot.height() * bar.count() / (float) maximumCount);
        float barWidth = Math.max(8f, slot * 0.60f);
        float x = distributionPlot.x() + index * slot + (slot - barWidth) * 0.5f;
        UiRect barRect = UiRect.of(x, distributionPlot.bottom() - barHeight, barWidth, barHeight);
        UiRoundedGlassPaintV1.fillArmor(context, barRect, bar.tone().argb(colors), 0.98f, 7f);
        distributionCounts
            .get(index)
            .draw(
                context,
                x - slot * 0.15f,
                barRect.y() - 18f,
                Math.max(1f, slot * 1.3f),
                16f,
                readableTone(colors, bar.tone(), AccountDashboardUiSupportV1.panelSurface(colors)),
                1f);
        boolean showLabel =
            (index & 1) == 0 && !(labelOddLastSlot && index == barCount - 2)
                || (labelOddLastSlot && index == barCount - 1);
        if (showLabel) {
          distributionLabels
              .get(index)
              .draw(
                  context,
                  distributionPlot.x() + index * slot - slot * 0.5f,
                  distributionPlot.bottom() + 6f,
                  Math.max(1f, slot * 2f),
                  18f,
                  colors.mutedText(),
                  1f);
        }
      }
    }

    private void paintDayBlocks(UiRenderContext context, UiTheme.Colors colors) {
      AccountDashboardUiSupportV1.paintPanel(context, dayBlockRect, 11f, false);
      float gap = 8f;
      float tileWidth = Math.max(40f, (dayBlockRect.width() - 32f - gap * 5f) / 6f);
      float tileY = dayBlockRect.y() + 36f;
      float tileHeight = Math.max(84f, dayBlockRect.height() - 48f);
      for (int index = 0; index < 6; index++) {
        float tileX = dayBlockRect.x() + 16f + index * (tileWidth + gap);
        UiRect tile = UiRect.of(tileX, tileY, tileWidth, tileHeight);
        UiRoundedGlassPaintV1.fillArmor(context, tile, colors.surfaceAlternate(), 0.86f, 8f);
        AccountCalendarContentV1.DayBlockV1 block = content.dayBlocks().get(index);
        DayBlockTexts text = blockTexts[index];
        int labelHeight = Math.max(1, text.label.lineHeight());
        int detailHeight = Math.max(1, text.detail.lineHeight());
        int valueHeight = Math.max(1, text.value.lineHeight());
        float labelY = tile.y() + 5f;
        float progressY = labelY + labelHeight + 3f;
        float valueY = tile.bottom() - 4f - valueHeight;
        float detailY = valueY - 2f - detailHeight;
        text.label.draw(
            context,
            tile.x() + 10f,
            labelY,
            Math.max(1f, tile.width() - 20f),
            labelHeight,
            colors.mutedText(),
            1f);
        AccountDashboardUiSupportV1.paintSemanticProgressTrack(
            context,
            UiRect.of(tile.x() + 10f, progressY, Math.max(1f, tile.width() - 20f), 9f),
            block.fraction(),
            block.tone());
        text.detail.draw(
            context,
            tile.x() + 10f,
            detailY,
            Math.max(1f, tile.width() - 20f),
            detailHeight,
            colors.mutedText(),
            1f);
        text.value.draw(
            context,
            tile.x() + 10f,
            valueY,
            Math.max(1f, tile.width() - 20f),
            valueHeight,
            readableTone(
                colors,
                block.tone(),
                TradingWorkstationPaletteV1.mixRgb(
                    AccountDashboardUiSupportV1.panelSurface(colors),
                    colors.surfaceAlternate(),
                    0.72f)),
            1f);
      }
    }

    @Override
    public boolean handleInput(UiInputEventV1 event) {
      if (event.kind() != UiInputEventV1.Kind.POINTER_DOWN) {
        return false;
      }
      AccountCalendarContentV1.CellV1 cell = cellAt(event.x(), event.y());
      if (cell == null) {
        return false;
      }
      if (cell.enabled()) {
        cell.activation().run();
      }
      return true;
    }

    /** 返回该点对应的日期格；网格外或尾行未使用槽位返回 null，禁用格仍返回自身以消费无效点击。 */
    private AccountCalendarContentV1.CellV1 cellAt(float x, float y) {
      if (!gridRect.isPositive() || !gridRect.contains(x, y)) {
        return null;
      }
      int column = Math.max(0, Math.min(COLUMNS - 1, (int) ((x - gridRect.x()) / cellWidth)));
      int row = Math.max(0, Math.min(ROWS - 1, (int) ((y - gridRect.y()) / cellHeight)));
      int index = row * COLUMNS + column;
      if (index < 0 || index >= content.days().size()) {
        return null;
      }
      return content.days().get(index);
    }

    /** 返回该点是否命中可激活日期格；数据链观察器在 pointer-down 前用它排除禁用格和空槽位。 */
    boolean activatesAt(float x, float y) {
      AccountCalendarContentV1.CellV1 cell = cellAt(x, y);
      return cell != null && cell.enabled();
    }

    private static final class DayBlockTexts {
      private final AccountDashboardUiSupportV1.PreparedText label;
      private final AccountDashboardUiSupportV1.PreparedText detail;
      private final AccountDashboardUiSupportV1.PreparedText value;

      private DayBlockTexts(
          AccountDashboardUiSupportV1.PreparedText label,
          AccountDashboardUiSupportV1.PreparedText detail,
          AccountDashboardUiSupportV1.PreparedText value) {
        this.label = label;
        this.detail = detail;
        this.value = value;
      }
    }
  }

  static final class YearBody extends UiNode {
    private static final int DAYS = 30;
    private final AccountCalendarContentV1.YearV1 content;
    private final AccountDashboardUiSupportV1.PreparedText[] metricLabels =
        new AccountDashboardUiSupportV1.PreparedText[4];
    private final AccountDashboardUiSupportV1.PreparedText[] metricValues =
        new AccountDashboardUiSupportV1.PreparedText[4];
    private final AccountDashboardUiSupportV1.PreparedText[] monthTitles =
        new AccountDashboardUiSupportV1.PreparedText[12];
    private final AccountDashboardUiSupportV1.PreparedText[] monthTotals =
        new AccountDashboardUiSupportV1.PreparedText[12];
    private final AccountDashboardUiSupportV1.PreparedText[] compactHeaders =
        new AccountDashboardUiSupportV1.PreparedText[6];
    private final AccountDashboardUiSupportV1.PreparedText[][] dayLabels =
        new AccountDashboardUiSupportV1.PreparedText[12][30];
    private final AccountDashboardUiSupportV1.PreparedText[][] valueLabels =
        new AccountDashboardUiSupportV1.PreparedText[12][30];
    private final UiRect[] monthRects = new UiRect[12];
    private UiRect summaryRect = UiRect.EMPTY;
    private float cellWidth;
    private float cellHeight;
    private float monthGridOffsetX = 6f;
    private float monthGridOffsetY = 44f;
    private float monthGridWidth;
    private float monthGridHeight;

    YearBody(AccountCalendarContentV1.YearV1 content) {
      super(UiStyle.of().fillWidth(true).fillHeight(true));
      this.content = Objects.requireNonNull(content, "year content");
      for (int index = 0; index < 4; index++) {
        AccountCalendarContentV1.YearMetricV1 metric = content.metrics().get(index);
        metricLabels[index] = AccountDashboardUiSupportV1.left(metric.label(), "default", 13);
        metricValues[index] =
            AccountDashboardUiSupportV1.right(metric.value(), "insignia15LTaa", 23);
      }
      for (int index = 0; index < 6; index++) {
        compactHeaders[index] =
            AccountDashboardUiSupportV1.center(Integer.toString(index + 1), "default", 11);
      }
      for (int month = 0; month < 12; month++) {
        AccountCalendarContentV1.YearMonthV1 item = content.months().get(month);
        monthTitles[month] = AccountDashboardUiSupportV1.left(item.title(), "insignia15LTaa", 15);
        monthTotals[month] = AccountDashboardUiSupportV1.right(item.total(), "insignia15LTaa", 14);
        for (int day = 0; day < 30; day++) {
          AccountCalendarContentV1.CellV1 cell = item.days().get(day);
          dayLabels[month][day] = AccountDashboardUiSupportV1.left(cell.dayLabel(), "default", 11);
          valueLabels[month][day] =
              AccountDashboardUiSupportV1.right(cell.valueLabel(), "default", 10);
        }
      }
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 1100, 760);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      float width = Math.max(1f, assignedBounds.width());
      float height = Math.max(1f, assignedBounds.height());
      float summaryHeight = height < 620f ? 42f : 54f;
      summaryRect =
          UiRect.of(
              assignedBounds.x() + 14f,
              assignedBounds.y() + 62f,
              Math.max(1f, width - 28f),
              summaryHeight);
      float gridTop = summaryRect.bottom() + 12f;
      float gridBottom = assignedBounds.bottom() - 14f;
      float gap = 8f;
      float monthWidth = Math.max(1f, (summaryRect.width() - gap * 3f) / 4f);
      float monthHeight = Math.max(1f, (gridBottom - gridTop - gap * 2f) / 3f);
      monthGridWidth = Math.max(1f, monthWidth - 12f);
      monthGridHeight = Math.max(1f, monthHeight - 48f);
      cellWidth = monthGridWidth / 6f;
      cellHeight = monthGridHeight / 5f;
      for (int month = 0; month < 12; month++) {
        int column = month % 4;
        int row = month / 4;
        monthRects[month] =
            UiRect.of(
                summaryRect.x() + column * (monthWidth + gap),
                gridTop + row * (monthHeight + gap),
                monthWidth,
                monthHeight);
      }
      float metricWidth = (summaryRect.width() - 8f * 3f) / 4f;
      for (int index = 0; index < 4; index++) {
        metricLabels[index].layout(Math.max(1, Math.round(metricWidth - 24f)), context);
        metricValues[index].layout(Math.max(1, Math.round(metricWidth - 24f)), context);
      }
      int compactWidth = Math.max(1, Math.round(cellWidth - 2f));
      for (int index = 0; index < 6; index++) {
        compactHeaders[index].layout(compactWidth, context);
      }
      for (int month = 0; month < 12; month++) {
        monthTitles[month].layout(
            Math.max(1, Math.round(monthRects[month].width() * 0.48f)), context);
        monthTotals[month].layout(
            Math.max(1, Math.round(monthRects[month].width() * 0.44f)), context);
        for (int day = 0; day < 30; day++) {
          dayLabels[month][day].layout(compactWidth, context);
          valueLabels[month][day].layout(compactWidth, context);
        }
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      AccountDashboardUiSupportV1.paintPanel(context, bounds(), 11f, true);
      float metricWidth = (summaryRect.width() - 8f * 3f) / 4f;
      for (int index = 0; index < 4; index++) {
        UiRect card =
            UiRect.of(
                summaryRect.x() + index * (metricWidth + 8f),
                summaryRect.y(),
                metricWidth,
                summaryRect.height());
        AccountDashboardUiSupportV1.paintPanel(context, card, 8f, false);
        metricLabels[index].draw(
            context,
            card.x() + 12f,
            card.y() + 4f,
            Math.max(1f, card.width() - 24f),
            19f,
            colors.mutedText(),
            1f);
        metricValues[index].draw(
            context,
            card.x() + 12f,
            card.y() + 22f,
            Math.max(1f, card.width() - 24f),
            28f,
            readableTone(
                colors,
                content.metrics().get(index).tone(),
                AccountDashboardUiSupportV1.panelSurface(colors)),
            1f);
      }
      for (int month = 0; month < 12; month++) {
        paintMonth(context, colors, month);
      }
    }

    private void paintMonth(UiRenderContext context, UiTheme.Colors colors, int month) {
      UiRect rect = monthRects[month];
      AccountCalendarContentV1.YearMonthV1 item = content.months().get(month);
      if (item.selected()) {
        // 选中月份不再在普通卡片外再套一条 1.4px 轮廓，而是直接让共享装甲板把
        // 冷青外沿混向焦点色；选中与未选中的几何、文字安全区及命中范围完全一致。
        UiRoundedGlassPaintV1.fillPanel(
            context,
            rect,
            AccountDashboardUiSupportV1.panelSurface(colors),
            1f,
            9f,
            colors.focus(),
            0.62f);
      } else {
        AccountDashboardUiSupportV1.paintPanel(context, rect, 9f, false);
      }
      monthTitles[month].draw(
          context,
          rect.x() + 10f,
          rect.y() + 5f,
          Math.max(1f, rect.width() * 0.48f),
          25f,
          colors.text(),
          1f);
      monthTotals[month].draw(
          context,
          rect.right() - 10f - rect.width() * 0.44f,
          rect.y() + 5f,
          Math.max(1f, rect.width() * 0.44f),
          25f,
          readableTone(colors, item.totalTone(), AccountDashboardUiSupportV1.panelSurface(colors)),
          1f);
      for (int header = 0; header < 6; header++) {
        compactHeaders[header].draw(
            context,
            rect.x() + monthGridOffsetX + header * cellWidth,
            rect.y() + 30f,
            Math.max(1f, cellWidth),
            14f,
            colors.mutedText(),
            1f);
      }
      for (int day = 0; day < DAYS; day++) {
        int column = day % 6;
        int row = day / 6;
        UiRect cellRect =
            UiRect.of(
                rect.x() + monthGridOffsetX + column * cellWidth + 1f,
                rect.y() + monthGridOffsetY + row * cellHeight + 1f,
                Math.max(1f, cellWidth - 2f),
                Math.max(1f, cellHeight - 2f));
        paintCell(
            context,
            cellRect,
            item.days().get(day),
            dayLabels[month][day],
            valueLabels[month][day],
            true);
      }
    }

    @Override
    public boolean handleInput(UiInputEventV1 event) {
      if (event.kind() != UiInputEventV1.Kind.POINTER_DOWN) {
        return false;
      }
      AccountCalendarContentV1.CellV1 cell = cellAt(event.x(), event.y());
      if (cell == null) {
        return false;
      }
      if (cell.enabled()) {
        cell.activation().run();
      }
      return true;
    }

    /** 返回该点对应的年度某月日期格；未命中任何月份网格或尾行非法槽位返回 null。 */
    private AccountCalendarContentV1.CellV1 cellAt(float x, float y) {
      for (int month = 0; month < 12; month++) {
        UiRect rect = monthRects[month];
        UiRect grid =
            UiRect.of(
                rect.x() + monthGridOffsetX,
                rect.y() + monthGridOffsetY,
                monthGridWidth,
                monthGridHeight);
        if (!grid.contains(x, y)) {
          continue;
        }
        int column = Math.max(0, Math.min(5, (int) ((x - grid.x()) / cellWidth)));
        int row = Math.max(0, Math.min(4, (int) ((y - grid.y()) / cellHeight)));
        int day = row * 6 + column;
        if (day < 0 || day >= DAYS) {
          return null;
        }
        return content.months().get(month).days().get(day);
      }
      return null;
    }

    /** 返回该点是否命中可激活年度日期格；禁用格仍消费点击但不会污染生产动作观察。 */
    boolean activatesAt(float x, float y) {
      AccountCalendarContentV1.CellV1 cell = cellAt(x, y);
      return cell != null && cell.enabled();
    }
  }
}
