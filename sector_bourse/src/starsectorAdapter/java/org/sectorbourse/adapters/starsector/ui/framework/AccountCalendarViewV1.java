/*
 * 职责：构建账户全屏交易日历的生产 retained 主视图，并处理范围、日期导航和金额/百分比切换。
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
  private final int width;
  private final int height;
  private final AccountCalendarContentV1 content;
  private final AccountCalendarContentV1.ToolbarV1 toolbar;
  private final Tabs scopeTabs;
  private final Tabs metricTabs;
  private final Button previousButton;
  private final Button nextButton;
  private final AccountDashboardUiSupportV1.PreparedText periodLabel;
  private final UiNode body;
  private final List<UiNode> focusTargets;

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
    addChild(body);
    addChild(scopeTabs);
    addChild(previousButton);
    addChild(nextButton);
    addChild(metricTabs);
    List<UiNode> targets = new ArrayList<UiNode>();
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
    int scopeWidth = Math.min(154, Math.max(104, width / 5));
    int metricWidth = Math.min(192, Math.max(124, width / 4));
    int availableCenter = Math.max(160, width - scopeWidth - metricWidth - 24);
    int centerLeft = x + scopeWidth + 8;
    int centerWidth = Math.max(150, availableCenter);
    int centerX = centerLeft + centerWidth / 2;
    int prevX = centerX - 126;
    if (prevX < x + scopeWidth + 6) {
      prevX = x + scopeWidth + 6;
    }
    int nextX = centerX + 96;
    if (nextX + 30 > x + width - metricWidth - 6) {
      nextX = x + width - metricWidth - 36;
    }
    int periodX = prevX + 34;
    int periodWidth = Math.max(48, nextX - periodX - 4);
    UiLayoutPass.layoutChild(scopeTabs, UiRect.of(x, y + 5, scopeWidth, 32), context);
    UiLayoutPass.layoutChild(
        metricTabs, UiRect.of(x + width - metricWidth, y + 5, metricWidth, 32), context);
    UiLayoutPass.layoutChild(previousButton, UiRect.of(prevX, y + 5, 30, 32), context);
    UiLayoutPass.layoutChild(nextButton, UiRect.of(nextX, y + 5, 30, 32), context);
    periodLabel.layout(periodWidth, context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    super.paint(context);
    int toolbarX;
    int toolbarWidth;
    if (content instanceof AccountCalendarContentV1.MonthV1) {
      float leftWidth = Math.max(320f, Math.min(760f, Math.max(360f, bounds().width() * 0.58f)));
      leftWidth = Math.min(leftWidth, Math.max(320f, bounds().width() - PADDING * 2 - 230f));
      toolbarX = Math.round(bounds().x()) + PADDING + 12;
      toolbarWidth = Math.max(180, Math.round(leftWidth) - 24);
    } else {
      toolbarX = Math.round(bounds().x()) + PADDING + 12;
      toolbarWidth = Math.max(220, Math.round(bounds().width()) - PADDING * 2 - 24);
    }
    int scopeWidth = Math.min(154, Math.max(104, toolbarWidth / 5));
    int metricWidth = Math.min(192, Math.max(124, toolbarWidth / 4));
    int centerLeft = toolbarX + scopeWidth + 8;
    int centerWidth = Math.max(150, toolbarWidth - scopeWidth - metricWidth - 24);
    int centerX = centerLeft + centerWidth / 2;
    int prevX = Math.max(toolbarX + scopeWidth + 6, centerX - 126);
    int nextX = centerX + 96;
    if (nextX + 30 > toolbarX + toolbarWidth - metricWidth - 6) {
      nextX = toolbarX + toolbarWidth - metricWidth - 36;
    }
    int periodX = prevX + 34;
    int periodWidth = Math.max(48, nextX - periodX - 4);
    periodLabel.draw(
        context,
        periodX,
        bounds().y() + PADDING + 8 + 5,
        periodWidth,
        32,
        context.theme().colors().text(),
        1f);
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
