/*
 * 职责：构建账户全屏交易日历的生产 retained 主视图，并处理返回账户、范围、日期导航和金额/百分比切换。
 * 数据流：消费 AccountCalendarContentV1，内部根据月历/年历选择同一套生产绘制节点。
 * 不变量：工具栏只包含真实可执行或明确禁用控件；月/年正文互斥且只存在一个滚动 owner 之外无重复层。
 * 边界：不读取时钟或账本，不计算日盈亏；边框、颜色和文字全部来自内容与当前主题。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 账户交易日历的全屏 retained 页面。 */
public final class AccountCalendarViewV1 extends UiContainer implements RetainedPageViewV1 {
  private static final int PADDING = 8;
  private static final int TOOLBAR_BUTTON_HEIGHT = 32;
  private static final int TOOLBAR_GAP = 6;
  private static final int NAV_ARROW_WIDTH = 30;
  private static final int NAV_INNER_GAP = 4;
  private static final int MIN_PERIOD_WIDTH = 48;
  private static final int MAX_PERIOD_WIDTH = 160;
  private final int width;
  private final int height;
  private final AccountCalendarContentV1 content;
  private final AccountCalendarContentV1.ToolbarV1 toolbar;
  private final Tabs scopeTabs;
  private final Tabs metricTabs;
  private final Button closeButton;
  private final Button previousButton;
  private final Button nextButton;
  private final AccountDashboardUiSupportV1.PreparedText periodLabel;
  private final UiNode body;
  private final List<UiNode> focusTargets;
  private float periodTextX;
  private float periodTextY;
  private int periodTextWidth;
  private int periodTextHeight;

  public AccountCalendarViewV1(int width, int height, AccountCalendarContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("account calendar requires positive size");
    }
    this.width = width;
    this.height = height;
    this.content = Objects.requireNonNull(content, "content");
    toolbar = content.toolbar();
    UiTheme.Colors colors = UiTheme.defaults().colors();
    UiProductionDataChainV1.bindField(this, "account.calendar");
    scopeTabs =
        new Tabs(
            UiStyle.of().height(32).padding(2),
            toolbar.scopeLabels(),
            UiTextStyle.singleLine("insignia15LTaa", 13)
                .alignment(UiTextAlignment.CENTER)
                .ellipsize(true),
            colors.text(),
            colors.mutedText(),
            toolbar.selectedScope(),
            toolbar.scopeListener());
    UiProductionDataChainV1.bindControl(scopeTabs, "@account-calendar-scope");
    metricTabs =
        new Tabs(
            UiStyle.of().height(32).padding(2),
            toolbar.metricLabels(),
            UiTextStyle.singleLine("insignia15LTaa", 13)
                .alignment(UiTextAlignment.CENTER)
                .ellipsize(true),
            colors.text(),
            colors.mutedText(),
            toolbar.selectedMetric(),
            toolbar.metricListener());
    UiProductionDataChainV1.bindControl(metricTabs, "@account-calendar-metric");
    closeButton =
        navButton(toolbar.closeLabel(), toolbar.closeAction(), true, "account-calendar-close");
    previousButton =
        navButton(
            toolbar.previousLabel(),
            toolbar.previousAction(),
            toolbar.previousEnabled(),
            "account-calendar-previous");
    nextButton =
        navButton(
            toolbar.nextLabel(),
            toolbar.nextAction(),
            toolbar.nextEnabled(),
            "account-calendar-next");
    periodLabel = AccountDashboardUiSupportV1.center(toolbar.periodLabel(), "insignia15LTaa", 24);
    if (content instanceof AccountCalendarContentV1.MonthV1) {
      body = new AccountCalendarBodyViewsV1.MonthBody((AccountCalendarContentV1.MonthV1) content);
    } else if (content instanceof AccountCalendarContentV1.YearV1) {
      body = new AccountCalendarBodyViewsV1.YearBody((AccountCalendarContentV1.YearV1) content);
    } else {
      throw new IllegalArgumentException("unsupported account calendar content");
    }
    UiProductionDataChainV1.bindControl(
        body,
        content instanceof AccountCalendarContentV1.MonthV1
            ? "@account-calendar-month-grid"
            : "@account-calendar-year-grid");
    addChild(body);
    addChild(scopeTabs);
    addChild(closeButton);
    addChild(previousButton);
    addChild(nextButton);
    addChild(metricTabs);
    List<UiNode> targets = new ArrayList<UiNode>();
    // 返回账户位于工具栏最左侧，是离开全屏日历的首要焦点入口；其余焦点顺序仍从范围到日期再到指标。
    targets.add(closeButton);
    targets.add(scopeTabs);
    targets.add(previousButton);
    targets.add(body);
    targets.add(nextButton);
    targets.add(metricTabs);
    focusTargets = Collections.unmodifiableList(targets);
  }

  @Override
  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, height);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  /** 供匹配测试确认“返回账户”确实是可点击 retained 节点，而不是只画出来的文字。 */
  Button closeButton() {
    return closeButton;
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int x = Math.round(assignedBounds.x()) + PADDING;
    int y = Math.round(assignedBounds.y()) + PADDING;
    int innerWidth = Math.max(1, Math.round(assignedBounds.width()) - PADDING * 2);
    int innerHeight = Math.max(1, Math.round(assignedBounds.height()) - PADDING * 2);
    int toolbarX;
    int toolbarWidth;
    if (content instanceof AccountCalendarContentV1.MonthV1) {
      float leftWidth = Math.max(320f, Math.min(760f, Math.max(360f, innerWidth * 0.58f)));
      leftWidth = Math.min(leftWidth, Math.max(320f, innerWidth - 230f));
      toolbarX = x + 12;
      toolbarWidth = Math.max(180, Math.round(leftWidth) - 24);
    } else {
      toolbarX = x + 12;
      toolbarWidth = Math.max(220, innerWidth - 24);
    }
    layoutToolbar(toolbarX, y + 8, toolbarWidth, context);
    UiLayoutPass.layoutChild(body, UiRect.of(x, y, innerWidth, innerHeight), context);
  }

  private void layoutToolbar(int x, int y, int width, UiTextMeasureContext context) {
    int buttonY = y + 5;
    int closeWidth = clamp(Math.round(width * 0.12f), 64, 96);
    int scopeWidth = clamp(Math.round(width * 0.19f), 82, 148);
    int metricWidth = clamp(Math.round(width * 0.23f), 96, 176);
    int minCenterWidth = NAV_ARROW_WIDTH * 2 + NAV_INNER_GAP * 2 + MIN_PERIOD_WIDTH;
    int centerWidth = width - closeWidth - scopeWidth - metricWidth - TOOLBAR_GAP * 3;
    if (centerWidth < minCenterWidth) {
      // 极限窄视口下先压缩两侧辅助组，保证返回/前后翻页/周期标题仍互不重叠。
      int deficit = minCenterWidth - centerWidth;
      int reduceScope = Math.min(deficit, Math.max(0, scopeWidth - 64));
      scopeWidth -= reduceScope;
      deficit -= reduceScope;
      int reduceMetric = Math.min(deficit, Math.max(0, metricWidth - 80));
      metricWidth -= reduceMetric;
      deficit -= reduceMetric;
      int reduceClose = Math.min(deficit, Math.max(0, closeWidth - 56));
      closeWidth -= reduceClose;
    }
    int closeX = x;
    int scopeX = closeX + closeWidth + TOOLBAR_GAP;
    int metricX = x + width - metricWidth;
    int centerLeft = scopeX + scopeWidth + TOOLBAR_GAP;
    int centerRight = metricX - TOOLBAR_GAP;
    centerWidth = Math.max(1, centerRight - centerLeft);
    int periodWidth =
        Math.max(
            MIN_PERIOD_WIDTH,
            Math.min(MAX_PERIOD_WIDTH, centerWidth - NAV_ARROW_WIDTH * 2 - NAV_INNER_GAP * 2));
    int navWidth = NAV_ARROW_WIDTH * 2 + NAV_INNER_GAP * 2 + periodWidth;
    int navX = centerLeft + Math.max(0, (centerWidth - navWidth) / 2);
    int previousX = navX;
    int periodX = previousX + NAV_ARROW_WIDTH + NAV_INNER_GAP;
    int nextX = periodX + periodWidth + NAV_INNER_GAP;
    UiLayoutPass.layoutChild(
        closeButton, UiRect.of(closeX, buttonY, closeWidth, TOOLBAR_BUTTON_HEIGHT), context);
    UiLayoutPass.layoutChild(
        scopeTabs, UiRect.of(scopeX, buttonY, scopeWidth, TOOLBAR_BUTTON_HEIGHT), context);
    UiLayoutPass.layoutChild(
        metricTabs, UiRect.of(metricX, buttonY, metricWidth, TOOLBAR_BUTTON_HEIGHT), context);
    UiLayoutPass.layoutChild(
        previousButton,
        UiRect.of(previousX, buttonY, NAV_ARROW_WIDTH, TOOLBAR_BUTTON_HEIGHT),
        context);
    UiLayoutPass.layoutChild(
        nextButton, UiRect.of(nextX, buttonY, NAV_ARROW_WIDTH, TOOLBAR_BUTTON_HEIGHT), context);
    periodLabel.layout(periodWidth, context);
    // 周期文字不是交互节点，保留布局阶段算好的矩形，避免每帧重复推算与轴按钮错位。
    periodTextX = periodX;
    periodTextY = buttonY;
    periodTextWidth = periodWidth;
    periodTextHeight = TOOLBAR_BUTTON_HEIGHT;
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    super.paint(context);
    if (periodTextWidth <= 0 || periodTextHeight <= 0) {
      return;
    }
    periodLabel.draw(
        context,
        periodTextX,
        periodTextY,
        periodTextWidth,
        periodTextHeight,
        context.theme().colors().text(),
        1f);
  }

  private static int clamp(int value, int minimum, int maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }

  private static Button navButton(
      String label, Runnable action, boolean enabled, String dataChainId) {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    Button button =
        new Button(
            UiStyle.of().height(32).padding(2),
            label,
            UiTextStyle.singleLine("insignia15LTaa", 18).alignment(UiTextAlignment.CENTER),
            colors.focus(),
            colors.focus(),
            ignored -> {
              action.run();
              return true;
            });
    button.setEnabled(enabled);
    UiProductionDataChainV1.bindControl(button, dataChainId);
    return button;
  }
}
