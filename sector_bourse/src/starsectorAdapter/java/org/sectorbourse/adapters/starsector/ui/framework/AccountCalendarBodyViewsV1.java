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
    private final AccountDashboardUiSupportV1.PreparedText[] dayLabels =
        new AccountDashboardUiSupportV1.PreparedText[30];
    private final AccountDashboardUiSupportV1.PreparedText[] valueLabels =
        new AccountDashboardUiSupportV1.PreparedText[30];
    private final AccountDashboardUiSupportV1.PreparedText chartTitle;
    private final AccountDashboardUiSupportV1.PreparedText chartHeadline;
    private final AccountDashboardUiSupportV1.PreparedText axisStart;
    private final AccountDashboardUiSupportV1.PreparedText axisMiddle;
    private final AccountDashboardUiSupportV1.PreparedText axisEnd;
    private final AccountDashboardUiSupportV1.PreparedText attributionTitle;
    private final AccountDashboardUiSupportV1.PreparedText attributionCaption;
    private final List<ContributionTexts> contributionTexts = new ArrayList<ContributionTexts>();
    private UiRect leftCardRect = UiRect.EMPTY;
    private UiRect gridRect = UiRect.EMPTY;
    private UiRect cumulativeRect = UiRect.EMPTY;
    private UiRect attributionRect = UiRect.EMPTY;
    private UiRect cumulativePlot = UiRect.EMPTY;
    private UiRect attributionPlot = UiRect.EMPTY;
    private float cellWidth;
    private float cellHeight;

    MonthBody(AccountCalendarContentV1.MonthV1 content) {
      super(UiStyle.of().fillWidth(true).fillHeight(true));
      this.content = Objects.requireNonNull(content, "month content");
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
      attributionTitle =
          AccountDashboardUiSupportV1.left(content.attribution().title(), "insignia15LTaa", 17);
      attributionCaption =
          AccountDashboardUiSupportV1.left(content.attribution().caption(), "default", 12);
      for (AccountCalendarContentV1.ContributionV1 row : content.attribution().rows()) {
        contributionTexts.add(
            new ContributionTexts(
                AccountDashboardUiSupportV1.left(row.label(), "default", 13),
                AccountDashboardUiSupportV1.right(row.valueText(), "insignia15LTaa", 15)));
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
      // 五日汇总卡曾占去月历下方整条高度，但它只是重复每日净额，还让 30 个主日期格变小。
      // 删除后月历卡直接吃满可用高度，30 日表格成为唯一日期入口，不再用错误列标题暗示五日分组。
      leftCardRect = UiRect.of(assignedBounds.x(), assignedBounds.y(), leftWidth, outerHeight);
      gridRect =
          UiRect.of(
              leftCardRect.x() + 14f,
              leftCardRect.y() + 62f,
              Math.max(1f, leftCardRect.width() - 28f),
              Math.max(1f, leftCardRect.height() - 76f));
      cellWidth = gridRect.width() / COLUMNS;
      cellHeight = gridRect.height() / ROWS;
      float analyticsX = assignedBounds.x() + leftWidth + gap;
      float analyticsWidth = Math.max(1f, outerWidth - leftWidth - gap);
      // 累计曲线看走势，归因卡解释来源；两者各占一半并保留最小可读高度，
      // 不再把同一批日净额重新装箱成直方图。归因卡至少需要标题、说明和四行方向条。
      float cumulativeHeight = Math.max(170f, (outerHeight - gap) * 0.52f);
      cumulativeHeight = Math.min(cumulativeHeight, Math.max(170f, outerHeight - gap - 176f));
      cumulativeRect = UiRect.of(analyticsX, assignedBounds.y(), analyticsWidth, cumulativeHeight);
      attributionRect =
          UiRect.of(
              analyticsX,
              cumulativeRect.bottom() + gap,
              analyticsWidth,
              Math.max(150f, outerHeight - cumulativeHeight - gap));
      cumulativePlot =
          UiRect.of(
              cumulativeRect.x() + 20f,
              cumulativeRect.y() + 52f,
              Math.max(1f, cumulativeRect.width() - 40f),
              Math.max(70f, cumulativeRect.height() - 86f));
      attributionPlot =
          UiRect.of(
              attributionRect.x() + 22f,
              attributionRect.y() + 68f,
              Math.max(1f, attributionRect.width() - 44f),
              Math.max(60f, attributionRect.height() - 88f));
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
      attributionTitle.layout(Math.max(60, Math.round(attributionRect.width() * 0.45f)), context);
      attributionCaption.layout(Math.max(80, Math.round(attributionRect.width() - 32f)), context);
      int contributionLabelWidth = Math.max(54, Math.round(attributionPlot.width() * 0.58f));
      int contributionValueWidth = Math.max(48, Math.round(attributionPlot.width() * 0.34f));
      for (ContributionTexts row : contributionTexts) {
        row.label.layout(contributionLabelWidth, context);
        row.value.layout(contributionValueWidth, context);
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      // 月历正文位于宿主一级面板内部；这里只画月历、走势和归因卡片，不能再次铺整块底板，
      // 否则宿主外框与正文内框之间会露出 8px 空白，形成预览和实机都出现过的框中框。
      AccountDashboardUiSupportV1.paintPanel(context, leftCardRect, 11f, true);
      paintChartCards(context, colors);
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

    /**
     * 绘制“累计走势 + 月度归因”两张互补分析卡。
     *
     * <p>过去这里把右侧下半区让给日盈亏直方图：只显示某个金额档位出现多少次，既不能点回对应日期， 也不能说明收益来源；而且切到百分比模式时标签仍按金额刻度渲染，模式之间自相矛盾。新卡片不再
     * 重算净额，只把 Presenter 已提交的方向性贡献画成围绕零线的横条，并把当前选中日标在累计曲线上。
     */
    private void paintChartCards(UiRenderContext context, UiTheme.Colors colors) {
      AccountDashboardUiSupportV1.paintPanel(context, cumulativeRect, 11f, true);
      AccountDashboardUiSupportV1.paintPanel(context, attributionRect, 11f, false);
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
      // 曲线按整月净额方向读取 LunaLib 配置后的语义色，不再固定画成焦点蓝；
      // 选中日定位环仍用独立焦点色，因此即使曲线是红/绿也不会丢失当前选择。
      int curveColor = readableTone(colors, content.cumulative().headlineTone(), colors.surface());
      context.drawLines(segments, curveColor, 2.2f, 0.96f);
      UiRoundedGlassPaintV1.fill(
          context, UiRect.of(lastX - 4f, lastY - 4f, 8f, 8f), curveColor, 1f, 4f);
      int selectedPointIndex = content.cumulative().selectedPointIndex();
      if (selectedPointIndex >= 0 && selectedPointIndex < points.size()) {
        // 选中日指示线使用数据焦点色而不是装饰色：它承担“当前右侧检查器对应曲线哪一点”的定位职责，
        // 不能盖住曲线主体，所以竖线低透明度、节点用空心环加中心点，并在无序列时安全跳过。
        float selectedX =
            cumulativePlot.x()
                + cumulativePlot.width() * selectedPointIndex / Math.max(1, points.size() - 1);
        float selectedY =
            cumulativePlot.bottom()
                - ((points.get(selectedPointIndex).floatValue() - minimum) / span)
                    * cumulativePlot.height();
        context.fill(
            UiRect.of(selectedX - 0.5f, cumulativePlot.y(), 1f, cumulativePlot.height()),
            colors.focus(),
            0.30f);
        UiRoundedGlassPaintV1.fillCircle(context, selectedX, selectedY, 6f, colors.surface(), 1f);
        UiRoundedGlassPaintV1.outlineCircle(
            context, selectedX, selectedY, 5.2f, colors.focus(), 0.96f, 1.6f);
        UiRoundedGlassPaintV1.fillCircle(context, selectedX, selectedY, 2.2f, colors.focus(), 1f);
      }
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

      attributionTitle.draw(
          context,
          attributionRect.x() + 16f,
          attributionRect.y() + 7f,
          Math.max(60f, attributionRect.width() * 0.45f),
          24f,
          colors.text(),
          1f);
      attributionCaption.draw(
          context,
          attributionRect.x() + 16f,
          attributionRect.y() + 31f,
          Math.max(80f, attributionRect.width() - 32f),
          18f,
          colors.mutedText(),
          1f);
      float zeroX = attributionPlot.x() + attributionPlot.width() * 0.5f;
      float halfWidth = Math.max(1f, attributionPlot.width() * 0.5f - 2f);
      int rowCount = Math.max(1, content.attribution().rows().size());
      float rowHeight = attributionPlot.height() / rowCount;
      int labelWidth = Math.max(54, Math.round(attributionPlot.width() * 0.58f));
      int valueWidth = Math.max(48, Math.round(attributionPlot.width() * 0.34f));
      float barHeight = Math.max(8f, Math.min(13f, rowHeight * 0.24f));
      for (int index = 0; index < content.attribution().rows().size(); index++) {
        AccountCalendarContentV1.ContributionV1 row = content.attribution().rows().get(index);
        ContributionTexts text = contributionTexts.get(index);
        float rowY = attributionPlot.y() + index * rowHeight;
        text.label.draw(
            context,
            attributionPlot.x(),
            rowY,
            labelWidth,
            Math.min(20f, rowHeight * 0.42f),
            colors.text(),
            1f);
        text.value.draw(
            context,
            attributionPlot.right() - valueWidth,
            rowY,
            valueWidth,
            Math.min(20f, rowHeight * 0.42f),
            readableTone(colors, row.tone(), AccountDashboardUiSupportV1.panelSurface(colors)),
            1f);
        float barY = rowY + Math.min(25f, rowHeight * 0.52f);
        float barMidY = barY + barHeight * 0.5f;
        // 每个分类各自保留一根零线短刻度，横条从零向正或负方向展开；不能把四类金额堆成总和，
        // 因为净值中的浮动估值残差与已实现/股息/费用并非同一账本流量口径。
        context.fill(
            UiRect.of(zeroX - 0.5f, barMidY - barHeight * 0.72f, 1f, barHeight * 1.44f),
            colors.border(),
            0.72f);
        float endpoint = zeroX + row.signedFraction() * halfWidth;
        float barStart = Math.min(zeroX, endpoint);
        float barWidth = Math.abs(endpoint - zeroX);
        if (barWidth >= 1f) {
          int barColor =
              row.tone().isDirectional()
                  ? colors.directionalDataFill(row.tone())
                  : row.tone().argb(colors);
          UiRoundedGlassPaintV1.fillArmor(
              context,
              UiRect.of(barStart, barY, barWidth, barHeight),
              barColor,
              0.98f,
              barHeight * 0.5f);
        }
        if (index + 1 < content.attribution().rows().size()) {
          AccountDashboardUiSupportV1.hairline(
              context, attributionPlot.x(), rowY + rowHeight - 1f, attributionPlot.right(), false);
        }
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

    private static final class ContributionTexts {
      private final AccountDashboardUiSupportV1.PreparedText label;
      private final AccountDashboardUiSupportV1.PreparedText value;

      private ContributionTexts(
          AccountDashboardUiSupportV1.PreparedText label,
          AccountDashboardUiSupportV1.PreparedText value) {
        this.label = label;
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
      // 年历正文同样由宿主 chart 区域提供一级装甲底板，只保留月份与指标卡片自身层级，
      // 避免在整页外框内再套一块同尺寸面板。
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
