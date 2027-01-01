/*
 * 职责：绘制全屏交易日历右栏的选中日期、月度摘要和当日动态三张只读卡。
 * 数据流：AccountCalendarInspectorContentV1 输出静态 PText 与几何，不创建输入控件。
 * 不变量：三张卡互不重叠；时间线、摘要与选中日保持同一列宽扫描基线。
 * 边界：不读取业务模型、不执行动作；全部颜色和字体来自当前主题与内容。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 全屏交易日历右侧只读检查器。 */
public final class AccountCalendarInspectorViewV1 extends UiNode implements RetainedPageViewV1 {
  private static final int PADDING = 10;
  private static final int GAP = 10;
  private final int width;
  private final int height;
  private final AccountCalendarInspectorContentV1 content;
  private final AccountDashboardUiSupportV1.PreparedText selectedTitle;
  private final AccountDashboardUiSupportV1.PreparedText selectedStatus;
  private final AccountDashboardUiSupportV1.PreparedText dateLine;
  private final AccountDashboardUiSupportV1.PreparedText headline;
  private final AccountDashboardUiSupportV1.PreparedText subline;
  private final List<RowTexts> selectedRows = new ArrayList<RowTexts>();
  private final AccountDashboardUiSupportV1.PreparedText summaryTitle;
  private final AccountDashboardUiSupportV1.PreparedText summaryTotal;
  private final AccountDashboardUiSupportV1.PreparedText winRateLabel;
  private final AccountDashboardUiSupportV1.PreparedText winRateValue;
  private final List<RowTexts> summaryRows = new ArrayList<RowTexts>();
  private final AccountDashboardUiSupportV1.PreparedText eventsTitle;
  private final List<EventTexts> events = new ArrayList<EventTexts>();
  private final AccountDashboardUiSupportV1.PreparedText gainLegend;
  private final AccountDashboardUiSupportV1.PreparedText lossLegend;
  private UiRect selectedRect = UiRect.EMPTY;
  private UiRect summaryRect = UiRect.EMPTY;
  private UiRect eventsRect = UiRect.EMPTY;
  private float eventStep = 48f;

  public AccountCalendarInspectorViewV1(
      int width, int height, AccountCalendarInspectorContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("calendar inspector requires positive size");
    }
    this.width = width;
    this.height = height;
    this.content = Objects.requireNonNull(content, "content");
    UiProductionDataChainV1.bindField(this, "account.calendar");
    UiProductionDataChainV1.bindField(this, "account.ledger");
    UiProductionDataChainV1.bindField(this, "account.summary");
    selectedTitle =
        AccountDashboardUiSupportV1.left(content.selectedDay().title(), "insignia15LTaa", 20);
    selectedStatus =
        AccountDashboardUiSupportV1.center(
            content.selectedDay().statusLabel(), "insignia15LTaa", 13);
    dateLine = AccountDashboardUiSupportV1.left(content.selectedDay().dateLine(), "default", 14);
    headline =
        AccountDashboardUiSupportV1.left(content.selectedDay().headline(), "insignia15LTaa", 30);
    subline = AccountDashboardUiSupportV1.left(content.selectedDay().subline(), "default", 14);
    for (AccountCalendarInspectorContentV1.KeyValueV1 row : content.selectedDay().rows()) {
      selectedRows.add(rowTexts(row));
    }
    summaryTitle =
        AccountDashboardUiSupportV1.left(content.monthSummary().title(), "insignia15LTaa", 20);
    summaryTotal =
        AccountDashboardUiSupportV1.right(content.monthSummary().total(), "insignia15LTaa", 21);
    winRateLabel =
        AccountDashboardUiSupportV1.left(content.monthSummary().winRateLabel(), "default", 14);
    winRateValue =
        AccountDashboardUiSupportV1.right(
            content.monthSummary().winRateValue(), "insignia15LTaa", 14);
    for (AccountCalendarInspectorContentV1.KeyValueV1 row : content.monthSummary().rows()) {
      summaryRows.add(rowTexts(row));
    }
    eventsTitle =
        AccountDashboardUiSupportV1.left(content.dayEvents().title(), "insignia15LTaa", 20);
    for (AccountCalendarInspectorContentV1.EventV1 event : content.dayEvents().events()) {
      events.add(
          new EventTexts(
              AccountDashboardUiSupportV1.left(event.time(), "default", 13),
              AccountDashboardUiSupportV1.left(event.description(), "default", 14),
              AccountDashboardUiSupportV1.right(event.value(), "insignia15LTaa", 14)));
    }
    gainLegend = AccountDashboardUiSupportV1.left(content.dayEvents().gainLegend(), "default", 12);
    lossLegend = AccountDashboardUiSupportV1.left(content.dayEvents().lossLegend(), "default", 12);
  }

  @Override
  public List<UiNode> focusTargets() {
    return Collections.emptyList();
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, height);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int viewWidth = Math.max(1, Math.round(assignedBounds.width()));
    int viewHeight = Math.max(1, Math.round(assignedBounds.height()));
    int innerWidth = Math.max(1, viewWidth - PADDING * 2);
    int innerHeight = Math.max(1, viewHeight - PADDING * 2);
    int selectedHeight =
        Math.round(AccountDashboardUiSupportV1.clamp(innerHeight * 0.34f, 230f, 306f));
    int summaryHeight =
        Math.round(AccountDashboardUiSupportV1.clamp(innerHeight * 0.29f, 190f, 252f));
    int eventsHeight = innerHeight - selectedHeight - summaryHeight - GAP * 2;
    if (eventsHeight < 160) {
      int deficit = 160 - eventsHeight;
      int takeSelected = Math.min(deficit / 2, Math.max(0, selectedHeight - 190));
      selectedHeight -= takeSelected;
      deficit -= takeSelected;
      int takeSummary = Math.min(deficit, Math.max(0, summaryHeight - 160));
      summaryHeight -= takeSummary;
      eventsHeight = Math.max(120, innerHeight - selectedHeight - summaryHeight - GAP * 2);
    }
    selectedRect = UiRect.of(PADDING, PADDING, innerWidth, selectedHeight);
    summaryRect = UiRect.of(PADDING, selectedRect.bottom() + GAP, innerWidth, summaryHeight);
    eventsRect = UiRect.of(PADDING, summaryRect.bottom() + GAP, innerWidth, eventsHeight);
    int width = Math.max(1, innerWidth - 32);
    selectedTitle.layout(Math.max(1, width - 96), context);
    // 英文 “Profitable” 比中文“盈利”宽；状态胶囊按最长常见英文状态预留，避免语义被省略号截断。
    selectedStatus.layout(78, context);
    dateLine.layout(width, context);
    headline.layout(width, context);
    subline.layout(width, context);
    for (RowTexts row : selectedRows) {
      row.label.layout(Math.max(1, width - 112), context);
      row.value.layout(104, context);
    }
    summaryTitle.layout(Math.max(1, width - 120), context);
    summaryTotal.layout(112, context);
    winRateLabel.layout(Math.max(1, width - 90), context);
    winRateValue.layout(84, context);
    for (RowTexts row : summaryRows) {
      row.label.layout(Math.max(1, width - 112), context);
      row.value.layout(104, context);
    }
    eventsTitle.layout(width, context);
    eventStep =
        events.isEmpty()
            ? 40f
            : Math.max(34f, Math.min(66f, (eventsHeight - 92f) / Math.max(1, events.size() - 1)));
    float descriptionWidth = Math.max(70f, width - 48f - 52f - 88f - 10f);
    for (EventTexts event : events) {
      event.time.layout(48, context);
      event.description.layout(Math.round(descriptionWidth), context);
      event.value.layout(82, context);
    }
    gainLegend.layout(76, context);
    lossLegend.layout(48, context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    AccountDashboardUiSupportV1.paintPanel(context, selectedRect, 12f, true);
    AccountDashboardUiSupportV1.paintPanel(context, summaryRect, 12f, false);
    AccountDashboardUiSupportV1.paintPanel(context, eventsRect, 12f, false);
    paintSelected(context, colors);
    paintSummary(context, colors);
    paintEvents(context, colors);
  }

  private void paintSelected(UiRenderContext context, UiTheme.Colors colors) {
    float x = selectedRect.x() + 16f;
    float width = Math.max(1f, selectedRect.width() - 32f);
    selectedTitle.draw(
        context, x, selectedRect.y() + 8f, Math.max(1f, width - 92f), 24f, colors.text(), 1f);
    UiRect chip = UiRect.of(selectedRect.right() - 16f - 78f, selectedRect.y() + 10f, 78f, 23f);
    AccountDashboardUiSupportV1.paintSoftChip(
        context, chip, content.selectedDay().statusTone(), 8f);
    int chipInset = UiBoxes.ARMOR_TEXT_INSET_COMPACT;
    selectedStatus.draw(
        context,
        chip.x() + chipInset,
        chip.y(),
        chip.width() - chipInset * 2f,
        chip.height(),
        AccountDashboardUiSupportV1.softChipText(colors, content.selectedDay().statusTone()),
        1f);
    dateLine.draw(context, x, selectedRect.y() + 45f, width, 19f, colors.mutedText(), 1f);
    headline.draw(
        context,
        x,
        selectedRect.y() + 67f,
        width,
        36f,
        content.selectedDay().headlineTone().argb(colors),
        1f);
    subline.draw(context, x, selectedRect.y() + 101f, width, 18f, colors.mutedText(), 1f);
    AccountDashboardUiSupportV1.hairline(
        context,
        selectedRect.x() + 14f,
        selectedRect.y() + 122f,
        selectedRect.right() - 14f,
        false);
    paintRows(context, colors, selectedRows, x, selectedRect.y() + 130f, width, 31f);
  }

  private void paintSummary(UiRenderContext context, UiTheme.Colors colors) {
    float x = summaryRect.x() + 16f;
    float width = Math.max(1f, summaryRect.width() - 32f);
    summaryTitle.draw(
        context, x, summaryRect.y() + 8f, Math.max(1f, width - 118f), 24f, colors.text(), 1f);
    summaryTotal.draw(
        context,
        summaryRect.right() - 16f - 112f,
        summaryRect.y() + 7f,
        112f,
        26f,
        content.monthSummary().totalTone().argb(colors),
        1f);
    winRateLabel.draw(
        context, x, summaryRect.y() + 42f, Math.max(1f, width - 90f), 18f, colors.mutedText(), 1f);
    winRateValue.draw(
        context,
        summaryRect.right() - 16f - 84f,
        summaryRect.y() + 42f,
        84f,
        18f,
        colors.focus(),
        1f);
    UiRect winRateTrack = UiRect.of(x, summaryRect.y() + 60f, width, 10f);
    AccountDashboardUiSupportV1.paintProgressTrack(
        context, winRateTrack, content.monthSummary().winRate(), colors.focus());
    AccountDashboardUiSupportV1.paintTicks(
        context,
        winRateTrack.x() + 4f,
        winRateTrack.y() - 2f,
        winRateTrack.right() - 4f,
        12,
        14f,
        colors.border(),
        0.28f);
    float winRateKnobX =
        winRateTrack.x()
            + winRateTrack.width()
                * AccountDashboardUiSupportV1.clamp(content.monthSummary().winRate(), 0f, 1f);
    UiRoundedGlassPaintV1.fillCircle(
        context, winRateKnobX, winRateTrack.y() + 5f, 5f, colors.surface(), 1f);
    UiRoundedGlassPaintV1.outlineCircle(
        context, winRateKnobX, winRateTrack.y() + 5f, 5f, colors.focus(), 0.92f, 1.3f);
    paintRows(context, colors, summaryRows, x, summaryRect.y() + 78f, width, 30f);
  }

  private void paintEvents(UiRenderContext context, UiTheme.Colors colors) {
    float x = eventsRect.x();
    float width = Math.max(1f, eventsRect.width());
    eventsTitle.draw(
        context, x + 16f, eventsRect.y() + 8f, Math.max(1f, width - 32f), 24f, colors.text(), 1f);
    if (events.isEmpty()) {
      return;
    }
    float lineX = x + 26f;
    float top = eventsRect.y() + 42f;
    float bottom =
        Math.min(eventsRect.bottom() - 24f, top + eventStep * Math.max(1, events.size() - 1) + 12f);
    context.fill(
        UiRect.of(lineX, top + 8f, 1f, Math.max(1f, bottom - top - 8f)), colors.border(), 0.72f);
    for (int index = 0; index < events.size(); index++) {
      EventTexts event = events.get(index);
      AccountCalendarInspectorContentV1.EventV1 item = content.dayEvents().events().get(index);
      float rowY = top + index * eventStep;
      UiRoundedGlassPaintV1.fill(
          context, UiRect.of(lineX - 4f, rowY + 6f, 8f, 8f), item.tone().argb(colors), 1f, 4f);
      event.time.draw(
          context, x + 38f, rowY, 48f, Math.min(26f, eventStep), colors.mutedText(), 1f);
      float descWidth = Math.max(70f, width - 32f - 38f - 48f - 6f - 88f);
      event.description.draw(
          context, x + 92f, rowY, descWidth, Math.min(26f, eventStep), colors.text(), 1f);
      event.value.draw(
          context,
          x + width - 16f - 82f,
          rowY,
          82f,
          Math.min(26f, eventStep),
          item.tone().argb(colors),
          1f);
    }
    float legendY = eventsRect.bottom() - 18f;
    UiRoundedGlassPaintV1.fill(
        context, UiRect.of(x + 14f, legendY, 8f, 8f), colors.positive(), 1f, 4f);
    gainLegend.draw(context, x + 28f, legendY - 5f, 76f, 18f, colors.mutedText(), 1f);
    UiRoundedGlassPaintV1.fill(
        context, UiRect.of(x + 112f, legendY, 8f, 8f), colors.negative(), 1f, 4f);
    lossLegend.draw(context, x + 126f, legendY - 5f, 48f, 18f, colors.mutedText(), 1f);
  }

  private static void paintRows(
      UiRenderContext context,
      UiTheme.Colors colors,
      List<RowTexts> rows,
      float x,
      float y,
      float width,
      float step) {
    for (int index = 0; index < rows.size(); index++) {
      RowTexts row = rows.get(index);
      float rowY = y + index * step;
      row.label.draw(context, x, rowY, Math.max(1f, width - 112f), 21f, colors.mutedText(), 1f);
      row.value.draw(context, x + width - 104f, rowY, 104f, 21f, row.tone.argb(colors), 1f);
      AccountDashboardUiSupportV1.hairline(context, x, rowY + 24f, x + width, false);
    }
  }

  private static RowTexts rowTexts(AccountCalendarInspectorContentV1.KeyValueV1 row) {
    return new RowTexts(
        AccountDashboardUiSupportV1.left(row.label(), "default", 13),
        AccountDashboardUiSupportV1.right(row.value(), "insignia15LTaa", 14),
        row.tone());
  }

  private static final class RowTexts {
    private final AccountDashboardUiSupportV1.PreparedText label;
    private final AccountDashboardUiSupportV1.PreparedText value;
    private final UiSemanticToneV1 tone;

    private RowTexts(
        AccountDashboardUiSupportV1.PreparedText label,
        AccountDashboardUiSupportV1.PreparedText value,
        UiSemanticToneV1 tone) {
      this.label = label;
      this.value = value;
      this.tone = tone;
    }
  }

  private static final class EventTexts {
    private final AccountDashboardUiSupportV1.PreparedText time;
    private final AccountDashboardUiSupportV1.PreparedText description;
    private final AccountDashboardUiSupportV1.PreparedText value;

    private EventTexts(
        AccountDashboardUiSupportV1.PreparedText time,
        AccountDashboardUiSupportV1.PreparedText description,
        AccountDashboardUiSupportV1.PreparedText value) {
      this.time = time;
      this.description = description;
      this.value = value;
    }
  }
}
