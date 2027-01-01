/*
 * 职责：以生产 retained 节点绘制账户右侧“资金划转、交易日历、结算待办”三卡检查器。
 * 数据流：消费 AccountInspectorContentV1，暴露输入框、预设、动作、日历格和嵌入式舷窗几何。
 * 不变量：三卡互不重叠；输入与动作使用真实共享控件；日历严格 30 个游戏日，7 列网格不伪造第 31 日。
 * 边界：不读取钱包或账本，不执行命令；嵌入式舷窗由宿主按 portholeBounds 绘制。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TextInputStateV1;

/** 账户右侧共享检查器。 */
public final class AccountInspectorViewV1 extends UiContainer implements RetainedPageViewV1 {
  private static final int PADDING = 10;
  private static final int GAP = 10;
  private static final int CALENDAR_CELL_HEIGHT = 36;
  private static final int CALENDAR_ROWS = 5;
  private static final TradingTextFieldV1.ClipboardPort NO_CLIPBOARD =
      new TradingTextFieldV1.ClipboardPort() {
        @Override
        public String readText() {
          return "";
        }

        @Override
        public void writeText(String text) {
          return;
        }
      };

  private final int width;
  private final int height;
  private final AccountInspectorContentV1 content;
  private final TradingTextFieldV1 amountField;
  private final List<Button> presetButtons;
  private final Button depositButton;
  private final Button withdrawButton;
  private final Grid calendarGrid;
  private final List<Button> calendarButtons;
  private final Button openCalendarButton;
  private final List<Button> obligationButtons;
  private final List<AccountDashboardUiSupportV1.PreparedText> obligationLabels =
      new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
  private final List<AccountDashboardUiSupportV1.PreparedText> obligationValues =
      new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
  private final List<NoticeView> noticeViews = new ArrayList<NoticeView>();
  private final AccountDashboardUiSupportV1.PreparedText transferTitle;
  private final AccountDashboardUiSupportV1.PreparedText transferAvailable;
  private final AccountDashboardUiSupportV1.PreparedText amountSuffix;
  private final AccountDashboardUiSupportV1.PreparedText calendarTitle;
  private final AccountDashboardUiSupportV1.PreparedText calendarMonth;
  private final AccountDashboardUiSupportV1.PreparedText obligationsTitle;
  private final List<UiNode> focusTargets;
  private UiRect transferRect = UiRect.EMPTY;
  private UiRect calendarRect = UiRect.EMPTY;
  private UiRect obligationsRect = UiRect.EMPTY;
  private UiRect amountFieldRect = UiRect.EMPTY;
  private UiRect calendarGridRect = UiRect.EMPTY;
  private UiRect portholeBounds = UiRect.EMPTY;
  private boolean calendarShowNotices = true;

  public AccountInspectorViewV1(int width, int height, AccountInspectorContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("account inspector requires positive size");
    }
    this.width = width;
    this.height = height;
    this.content = Objects.requireNonNull(content, "content");
    UiTheme.Colors colors = UiTheme.defaults().colors();
    UiProductionDataChainV1.bindField(this, "account.wallet");
    UiProductionDataChainV1.bindField(this, "account.calendar");
    UiProductionDataChainV1.bindField(this, "account.summary");
    UiProductionDataChainV1.bindField(this, "risk.summary");

    AccountInspectorContentV1.TransferV1 transfer = content.transfer();
    transferTitle = AccountDashboardUiSupportV1.left(transfer.title(), "insignia15LTaa", 20);
    transferAvailable =
        AccountDashboardUiSupportV1.center(
            transfer.availableLabel() + " " + transfer.availableValue(), "default", 14);
    amountSuffix = AccountDashboardUiSupportV1.right(transfer.amountSuffix(), "default", 14);
    TradingFormContentV1.TextInputSpecV1 input = transfer.amountInput();
    TextInputStateV1 state = new TextInputStateV1(input.initialValue(), 64, input.mode());
    state.blur();
    amountField =
        new TradingTextFieldV1(
            UiStyle.of().height(38),
            state,
            input.placeholder(),
            UiTextStyle.singleLine("insignia15LTaa", 22).ellipsize(true),
            input.clipboard() == null ? NO_CLIPBOARD : input.clipboard(),
            value -> input.listener().changed(value),
            value -> input.listener().submitted(value),
            input.listener()::cancelled,
            input.enabled(),
            transfer.amountSuffix().isEmpty() ? 0 : 30);
    UiProductionDataChainV1.bindControl(amountField, input.id());
    addChild(amountField);

    List<Button> createdPresets = new ArrayList<Button>();
    for (AccountInspectorContentV1.ActionV1 action : transfer.presets()) {
      Button button = actionButton(action, 24, 12, false);
      createdPresets.add(button);
      addChild(button);
    }
    presetButtons = Collections.unmodifiableList(createdPresets);
    depositButton = actionButton(transfer.depositAction(), 34, 14, true);
    withdrawButton = actionButton(transfer.withdrawAction(), 34, 14, false);
    addChild(depositButton);
    addChild(withdrawButton);

    AccountInspectorContentV1.CalendarV1 calendar = content.calendar();
    calendarTitle = AccountDashboardUiSupportV1.left(calendar.title(), "insignia15LTaa", 20);
    calendarMonth = AccountDashboardUiSupportV1.right(calendar.month(), "insignia15LTaa", 14);
    List<GridTrack> calendarColumns = new ArrayList<GridTrack>(6);
    for (int index = 0; index < 6; index++) {
      calendarColumns.add(GridTrack.weight(1f).min(36));
    }
    List<GridTrack> calendarRows = new ArrayList<GridTrack>(CALENDAR_ROWS);
    for (int index = 0; index < CALENDAR_ROWS; index++) {
      calendarRows.add(GridTrack.weight(1f).min(30));
    }
    List<UiNode> dayNodes = new ArrayList<UiNode>(30);
    List<Button> dayButtons = new ArrayList<Button>(30);
    for (ReadOnlyDataContentV1.CalendarDayV1 day : calendar.days()) {
      Button button =
          new Button(
              UiStyle.of().fillWidth(true).fillHeight(true).padding(1),
              day.label(),
              // 逻辑字号 11 由运行时 BMFont 与 Java2D 预览共享，避免 30 日格两行文字相互压住。
              UiTextStyle.singleLine("default11", 12)
                  .alignment(UiTextAlignment.CENTER)
                  .wrap(true, 2)
                  .ellipsize(false)
                  .lineGap(0),
              day.tone().argb(colors),
              colors.focus(),
              ignored -> {
                day.activation().run();
                return true;
              });
      button.setCalendarCell(true);
      button.setEnabled(day.enabled());
      button.setSelected(day.selected());
      UiProductionDataChainV1.bindControl(button, "@account-calendar-day");
      dayButtons.add(button);
      dayNodes.add(button);
    }
    calendarButtons = Collections.unmodifiableList(dayButtons);
    calendarGrid =
        new Grid(
            UiStyle.of().fillWidth(true).gap(3),
            calendarColumns,
            calendarRows,
            dayNodes.toArray(new UiNode[0]));
    addChild(calendarGrid);
    for (AccountInspectorContentV1.NoticeV1 notice : calendar.notices()) {
      if (noticeViews.size() >= 2) {
        break;
      }
      noticeViews.add(new NoticeView(notice));
    }
    openCalendarButton = actionButton(calendar.openAction(), 30, 13, false);
    addChild(openCalendarButton);

    AccountInspectorContentV1.ObligationsV1 obligations = content.obligations();
    obligationsTitle = AccountDashboardUiSupportV1.left(obligations.title(), "insignia15LTaa", 20);
    for (UiProgressPanelContentV1.RowV1 row : obligations.rows()) {
      obligationLabels.add(AccountDashboardUiSupportV1.left(row.label(), "default", 13));
      obligationValues.add(AccountDashboardUiSupportV1.right(row.value(), "insignia15LTaa", 14));
    }
    Button obligationButton = actionButton(obligations.action(), 30, 13, false);
    // 即使当前无可偿还余额，按钮仍以禁用态显示，玩家能明确看到“偿还负债”的入口与权限边界。
    obligationButtons = Collections.singletonList(obligationButton);
    addChild(obligationButton);

    List<UiNode> targets = new ArrayList<UiNode>();
    targets.add(amountField);
    targets.addAll(presetButtons);
    targets.add(depositButton);
    targets.add(withdrawButton);
    targets.addAll(calendarButtons);
    targets.add(openCalendarButton);
    targets.addAll(obligationButtons);
    focusTargets = Collections.unmodifiableList(targets);
  }

  @Override
  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  @Override
  public UiRect portholeBounds() {
    return portholeBounds;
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
    int gap = viewHeight < 720 ? 8 : GAP;
    int walletHeight =
        Math.round(AccountDashboardUiSupportV1.clamp(innerHeight * 0.24f, 150f, 200f));
    int obligationHeight =
        Math.round(AccountDashboardUiSupportV1.clamp(innerHeight * 0.24f, 140f, 204f));
    int calendarHeight = innerHeight - walletHeight - obligationHeight - gap * 2;
    if (calendarHeight < 190) {
      int deficit = 190 - calendarHeight;
      int takeWallet = Math.min(deficit / 2, Math.max(0, walletHeight - 130));
      walletHeight -= takeWallet;
      deficit -= takeWallet;
      int takeObligation = Math.min(deficit, Math.max(0, obligationHeight - 120));
      obligationHeight -= takeObligation;
      calendarHeight = Math.max(120, innerHeight - walletHeight - obligationHeight - gap * 2);
    }
    int walletY = PADDING;
    int calendarY = walletY + walletHeight + gap;
    int obligationsY = calendarY + calendarHeight + gap;
    transferRect = UiRect.of(PADDING, walletY, innerWidth, walletHeight);
    calendarRect = UiRect.of(PADDING, calendarY, innerWidth, calendarHeight);
    obligationsRect = UiRect.of(PADDING, obligationsY, innerWidth, obligationHeight);

    int tx = Math.round(transferRect.x()) + 16;
    int tw = Math.max(1, Math.round(transferRect.width()) - 32);
    transferTitle.layout(Math.min(150, tw - 110), context);
    transferAvailable.layout(Math.min(140, Math.max(82, tw / 3)), context);
    amountFieldRect = UiRect.of(tx, Math.round(transferRect.y()) + 43, tw, 38);
    UiLayoutPass.layoutChild(amountField, amountFieldRect, context);
    amountSuffix.layout(24, context);
    int presetGap = 6;
    int presetWidth =
        Math.max(
            1,
            Math.min(
                72,
                (tw - presetGap * Math.max(0, presetButtons.size() - 1))
                    / Math.max(1, presetButtons.size())));
    int presetsY = Math.round(transferRect.y()) + 93;
    for (int index = 0; index < presetButtons.size(); index++) {
      UiLayoutPass.layoutChild(
          presetButtons.get(index),
          UiRect.of(tx + index * (presetWidth + presetGap), presetsY, presetWidth, 24),
          context);
    }
    int buttonY = Math.round(transferRect.bottom()) - 44;
    int buttonWidth = Math.max(1, (tw - 6) / 2);
    UiLayoutPass.layoutChild(depositButton, UiRect.of(tx, buttonY, buttonWidth, 34), context);
    UiLayoutPass.layoutChild(
        withdrawButton, UiRect.of(tx + buttonWidth + 6, buttonY, buttonWidth, 34), context);

    int cx = Math.round(calendarRect.x()) + 16;
    int cw = Math.max(1, Math.round(calendarRect.width()) - 32);
    calendarTitle.layout(Math.max(1, cw - 92), context);
    calendarMonth.layout(86, context);
    int gridX = Math.round(calendarRect.x()) + 16;
    int gridW = Math.max(1, Math.round(calendarRect.width()) - 32);
    calendarShowNotices = calendarRect.height() >= 380f;
    int gridTop = Math.round(calendarRect.y()) + 44;
    int gridCellHeight = CALENDAR_CELL_HEIGHT;
    if (!calendarShowNotices) {
      int openY = Math.round(calendarRect.bottom()) - 42;
      int available = Math.max(25 * 5, openY - 10 - gridTop);
      gridCellHeight = Math.max(25, Math.min(CALENDAR_CELL_HEIGHT, available / CALENDAR_ROWS));
    }
    calendarGridRect = UiRect.of(gridX, gridTop, gridW, gridCellHeight * CALENDAR_ROWS);
    UiLayoutPass.layoutChild(calendarGrid, calendarGridRect, context);
    int eventsY = Math.round(calendarGridRect.bottom()) + 8;
    int noticeCount = noticeViews.size();
    int noticeTitleX = cx + 54 + 12;
    int noticeDetailX = cx + cw - 108;
    int noticeTitleWidth = Math.max(1, noticeDetailX - 8 - noticeTitleX);
    for (int index = 0; index < noticeCount; index++) {
      NoticeView notice = noticeViews.get(index);
      notice.date.layout(54, context);
      notice.title.layout(noticeTitleWidth, context);
      notice.detail.layout(108, context);
    }
    int openY = Math.round(calendarRect.bottom()) - 42;
    UiLayoutPass.layoutChild(openCalendarButton, UiRect.of(cx, openY, cw, 30), context);
    int holeY = eventsY + 76;
    int holeHeight = openY - 12 - holeY;
    if (calendarShowNotices && holeHeight >= 68) {
      portholeBounds =
          UiRect.of(
              Math.round(calendarRect.x()) + 22,
              holeY,
              Math.max(1, Math.round(calendarRect.width()) - 44),
              holeHeight);
    } else {
      portholeBounds = UiRect.EMPTY;
    }

    int ox = Math.round(obligationsRect.x()) + 16;
    int ow = Math.max(1, Math.round(obligationsRect.width()) - 32);
    obligationsTitle.layout(Math.max(1, ow - 20), context);
    int rowCount = obligationLabels.size();
    for (int index = 0; index < rowCount; index++) {
      obligationLabels.get(index).layout(Math.max(1, ow - 108), context);
      obligationValues.get(index).layout(104, context);
    }
    if (!obligationButtons.isEmpty()) {
      UiLayoutPass.layoutChild(
          obligationButtons.get(0),
          UiRect.of(ox, Math.round(obligationsRect.bottom()) - 42, ow, 30),
          context);
    }
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    // 账户检查器内嵌交易日历舷窗后，宿主只能画单色圆环让出透明区，无法保留一级装甲厚度。
    // 这里先按宿主同一切角和开口补齐整块检查器装甲，再绘制三张内部卡片；否则实机外框
    // 会比预览和公司页检查器更薄，用户会看到完全不一致的右侧面板层级。
    UiRoundedGlassPaintV1.fillArmorLayeredWithPortholeOpening(
        context,
        bounds(),
        context.theme().colors().surface(),
        1f,
        UiRoundedGlassPaintV1.panelRadius(context),
        portholeBounds);
    AccountDashboardUiSupportV1.paintPanel(context, transferRect, 12f, true);
    // 交易日历卡在布局阶段已经预留真实舷窗区域；绘制面层必须按同一孔位裁空，
    // 否则父壳层虽然已经透出 Campaign，后面的不透明卡片仍会把它完整盖成白块。
    // 没有足够剩余高度时 portholeBounds 为空，此时保持完整卡片，不伪造开口。
    if (portholeBounds.isPositive()) {
      UiRoundedGlassPaintV1.fillPanelWithPortholeOpening(
          context,
          calendarRect,
          12f,
          AccountDashboardUiSupportV1.panelSurface(context.theme().colors()),
          1f,
          portholeBounds);
    } else {
      AccountDashboardUiSupportV1.paintPanel(context, calendarRect, 12f, false);
    }
    AccountDashboardUiSupportV1.paintPanel(context, obligationsRect, 12f, false);
    paintTransferStatic(context);
    paintCalendarStatic(context);
    paintObligationsStatic(context);
    super.paint(context);
    // 输入框作为子节点先绘制，占位与内容不会覆盖右侧单位后缀。
    if (!content.transfer().amountSuffix().isEmpty()) {
      amountSuffix.draw(
          context,
          amountFieldRect.right() - 30f,
          amountFieldRect.y(),
          20f,
          amountFieldRect.height(),
          context.theme().colors().mutedText(),
          1f);
    }
  }

  private void paintTransferStatic(UiRenderContext context) {
    UiTheme.Colors colors = context.theme().colors();
    transferTitle.draw(
        context,
        transferRect.x() + 16f,
        transferRect.y() + 8f,
        Math.min(150f, transferRect.width() - 126f),
        24f,
        colors.text(),
        1f);
    float availableWidth = Math.min(140f, Math.max(82f, (transferRect.width() - 32f) / 3f));
    UiRect chip =
        UiRect.of(
            transferRect.right() - 16f - availableWidth,
            transferRect.y() + 8f,
            availableWidth,
            24f);
    // “可用资金”是独立信息徽章，使用与卡片一致的三层实体边；面层不变，
    // 因而右侧文本仍按 surfaceAlternate 进行对比度计算，不改变原有信息层级。
    UiRoundedGlassPaintV1.fillPanel(
        context, chip, colors.surfaceAlternate(), 1f, 8f, colors.border(), 0.10f);
    int chipInset = UiBoxes.ARMOR_TEXT_INSET_COMPACT;
    transferAvailable.draw(
        context,
        chip.x() + chipInset,
        chip.y(),
        chip.width() - chipInset * 2f,
        chip.height(),
        colors.focus(),
        1f);
  }

  private void paintCalendarStatic(UiRenderContext context) {
    UiTheme.Colors colors = context.theme().colors();
    calendarTitle.draw(
        context,
        calendarRect.x() + 16f,
        calendarRect.y() + 8f,
        Math.max(1f, calendarRect.width() - 124f),
        24f,
        colors.text(),
        1f);
    calendarMonth.draw(
        context,
        calendarRect.right() - 16f - 86f,
        calendarRect.y() + 8f,
        86f,
        24f,
        content.calendar().monthTone().argb(colors),
        1f);
    int eventsY = Math.round(calendarGridRect.bottom()) + 8;
    int visibleNotices = calendarShowNotices ? noticeViews.size() : 0;
    float noticeTitleX = calendarRect.x() + 16f + 54f + 12f;
    float noticeDetailX = calendarRect.right() - 16f - 108f;
    float noticeTitleWidth = Math.max(1f, noticeDetailX - 8f - noticeTitleX);
    for (int index = 0; index < visibleNotices; index++) {
      NoticeView notice = noticeViews.get(index);
      float rowY = eventsY + index * 38f;
      UiRect dateChip = UiRect.of(calendarRect.x() + 16f, rowY, 54f, 25f);
      // 日期徽章有独立外轮廓，使用压缩装甲板而不是单层白块；语义日期色仍只落在文字上，
      // 不把涨跌色铺进结构边，避免事件类型被误解成方向信号。
      UiRoundedGlassPaintV1.fillPanel(
          context, dateChip, colors.surface(), 1f, 7f, notice.tone.argb(colors), 0.24f);
      // 日期徽章只有 54px 宽，旧 2px 边距在共享装甲内圈下会压到斜切角；
      // 4px 紧凑安全区仍能容纳短游戏日期，同时保证中英文与缩放后不截断。
      int dateInset = UiBoxes.ARMOR_TEXT_INSET_COMPACT;
      notice.date.draw(
          context,
          dateChip.x() + dateInset,
          dateChip.y(),
          dateChip.width() - dateInset * 2f,
          dateChip.height(),
          notice.tone.argb(colors),
          1f);
      notice.title.draw(context, noticeTitleX, rowY, noticeTitleWidth, 25f, colors.text(), 1f);
      notice.detail.draw(context, noticeDetailX, rowY, 108f, 25f, colors.mutedText(), 1f);
    }
  }

  private void paintObligationsStatic(UiRenderContext context) {
    UiTheme.Colors colors = context.theme().colors();
    obligationsTitle.draw(
        context,
        obligationsRect.x() + 16f,
        obligationsRect.y() + 8f,
        Math.max(1f, obligationsRect.width() - 32f),
        24f,
        colors.text(),
        1f);
    int rowCount = obligationLabels.size();
    int availableRowsHeight = Math.max(1, Math.round(obligationsRect.height()) - 88);
    int rowStep = Math.max(24, Math.min(28, availableRowsHeight / Math.max(1, rowCount)));
    float width = Math.max(1f, obligationsRect.width() - 32f);
    for (int index = 0; index < rowCount; index++) {
      float rowY = obligationsRect.y() + 42f + index * rowStep;
      obligationLabels
          .get(index)
          .draw(
              context,
              obligationsRect.x() + 16f,
              rowY,
              Math.max(1f, width - 108f),
              Math.max(16f, rowStep - 6f),
              colors.mutedText(),
              1f);
      obligationValues
          .get(index)
          .draw(
              context,
              obligationsRect.right() - 16f - 104f,
              rowY,
              104f,
              Math.max(16f, rowStep - 6f),
              index < content.obligations().rows().size()
                  ? content.obligations().rows().get(index).tone().argb(colors)
                  : colors.text(),
              1f);
      AccountDashboardUiSupportV1.hairline(
          context,
          obligationsRect.x() + 16f,
          rowY + rowStep - 7f,
          obligationsRect.right() - 16f,
          false);
    }
  }

  private static Button actionButton(
      AccountInspectorContentV1.ActionV1 action, int height, int fontSize, boolean primary) {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    int textColor = primary ? colors.focus() : action.tone().argb(colors);
    Button button =
        new Button(
            UiStyle.of().fillWidth(true).height(height).padding(2),
            action.label(),
            UiTextStyle.singleLine("insignia15LTaa", fontSize)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 2)
                .ellipsize(false),
            textColor,
            primary ? colors.focus() : action.tone().argb(colors),
            ignored -> {
              action.activation().run();
              return true;
            });
    button.setEnabled(action.enabled());
    if (primary && action.enabled()) {
      // 主操作使用统一蓝色实心填充，不能沿用语义色把存入按钮染成绿色。
      button.setSelected(true);
    } else {
      button.setSelected(action.selected());
    }
    UiProductionDataChainV1.bindControl(button, action.id());
    return button;
  }

  private static final class NoticeView {
    private final AccountDashboardUiSupportV1.PreparedText date;
    private final AccountDashboardUiSupportV1.PreparedText title;
    private final AccountDashboardUiSupportV1.PreparedText detail;
    private final UiSemanticToneV1 tone;

    private NoticeView(AccountInspectorContentV1.NoticeV1 notice) {
      date = AccountDashboardUiSupportV1.center(notice.date(), "insignia15LTaa", 13);
      title = AccountDashboardUiSupportV1.left(notice.title(), "insignia15LTaa", 14);
      detail = AccountDashboardUiSupportV1.right(notice.detail(), "default", 13);
      tone = notice.tone();
    }
  }
}
