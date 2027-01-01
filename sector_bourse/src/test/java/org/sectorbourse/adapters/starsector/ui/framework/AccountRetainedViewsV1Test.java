/*
 * 测试职责：锁定账户紧凑日历的 30 日六列游戏历、逻辑字号解析与新增控件的生产数据链登记。
 * 边界：只构造 retained 页面并离线测量，不读取游戏、存档或真实账户。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.UiDataChainCollectorV1;

class AccountRetainedViewsV1Test {
  @Test
  void compactCalendarUsesThirtyDaySixColumnGameCalendar() {
    AccountInspectorViewV1 view = new AccountInspectorViewV1(430, 900, inspectorContent(false));
    layout(view, 430, 900);

    Set<Integer> days = new HashSet<Integer>();
    int calendarCells = 0;
    for (UiNode node : view.focusTargets()) {
      if (!(node instanceof Button)) {
        continue;
      }
      String label = ((Button) node).label();
      if (!label.contains("\n")) {
        continue;
      }
      calendarCells++;
      String dayText = label.substring(0, label.indexOf('\n'));
      int day = Integer.parseInt(dayText);
      days.add(Integer.valueOf(day));
      assertFalse(dayText.startsWith("0"), "compact calendar must not zero-pad day labels");
    }
    assertEquals(30, calendarCells);
    assertEquals(30, days.size());
    for (int day = 1; day <= 30; day++) {
      assertTrue(days.contains(Integer.valueOf(day)), "missing game day " + day);
    }
    assertFalse(days.contains(Integer.valueOf(31)));
    assertTrue(view.portholeBounds().isPositive());
    assertTrue(view.portholeBounds().bottom() <= 900f);
  }

  @Test
  void compactCalendarPaintsAroundReservedPortholeInsteadOfCoveringIt() {
    AccountInspectorViewV1 view = new AccountInspectorViewV1(430, 900, inspectorContent(false));
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(430f, 900f), context);
    root.paint(context);

    UiRect porthole = view.portholeBounds();
    assertTrue(porthole.isPositive());
    // 生产原语必须把孔向外扩出舷窗外框安全带，所以这里检查“开孔覆盖原孔且保留余量”，
    // 而不是要求记录文本逐字等于布局矩形；并要求外沿、金属倒角、内槽和面层四层都实际带孔，
    // 防止只画外圈后排成实心板，也防止新增暗槽悄悄盖住舷窗。
    long cutoutCount =
        context.chamferedRoundedHoleBounds().stream()
            .filter(
                hole ->
                    hole.x() < porthole.x()
                        && hole.y() < porthole.y()
                        && hole.right() > porthole.right()
                        && hole.bottom() > porthole.bottom())
            .count();
    assertTrue(
        cutoutCount >= 4L,
        "all four calendar armor layers must cut around the reserved porthole: "
            + context.chamferedRoundedHoleFills());
    assertEquals(
        view.bounds(), context.chamferedFillBounds().get(0), "账户检查器必须先用页面级四段装甲覆盖宿主舷窗单色环，再绘制内部三张卡片");
    assertTrue(
        context.chamferedFillBounds().get(0).width() - context.chamferedFillBounds().get(3).width()
            > 10f,
        "账户检查器外框不能借用卡片级细框，否则实机外框会比预览和公司页检查器更薄");
  }

  @Test
  void compactCalendarCellsUseChamferedArmorInsteadOfRoundedCapsules() {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    Button cell =
        new Button(
            UiStyle.fixed(48, 42),
            "3\n+1.0K",
            UiTextStyle.singleLine("default11", 13),
            colors.text(),
            colors.focus(),
            ignored -> true,
            true);
    cell.setCalendarCell(true);
    UiRoot root = new UiRoot(cell);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(48f, 42f), context);
    root.paint(context);

    assertFalse(context.chamferedFillBounds().isEmpty());
    assertFalse(context.chamferedStrokes().isEmpty());
    assertTrue(
        context.roundedFills().isEmpty(),
        "calendar day cells must not regress to rounded capsule fills");
  }

  @Test
  void logicalFontKeysResolveRequestedPixelSizeAndWeight() {
    UiLogicalFontV1.SpecV1 small = UiLogicalFontV1.resolve("default11");
    UiLogicalFontV1.SpecV1 strong = UiLogicalFontV1.resolve("default14bold");
    // 逻辑字号别名保留调用方层级，但最小三档统一抬到 13px；普通正文档在 12..15 上各加 2px。
    // 该下限只作用于 default 别名，显式字体键和展示型字号仍按原尺寸解析。
    assertEquals(13, small.pixelSize());
    assertFalse(small.bold());
    assertEquals(16, strong.pixelSize());
    assertTrue(strong.bold());
  }

  @Test
  void accountInspectorAndCalendarBindRegisteredProductionContracts() {
    UiDataChainCollectorV1 collector = new UiDataChainCollectorV1();
    UiProductionDataChainV1.Scope scope = UiProductionDataChainV1.collect(collector);
    try {
      new AccountDashboardViewV1(
          1366,
          768,
          AccountFixtureContentV1.dashboard(AccountActivityModeV1.LEDGER, ignored -> {}));
      new AccountInspectorViewV1(430, 900, inspectorContent(false));
      new AccountCalendarViewV1(1100, 760, calendarContent(() -> {}));
      new AccountCalendarViewV1(
          1100, 760, AccountFixtureContentV1.calendar(true, false, ignored -> {}));
    } finally {
      scope.close();
    }
    assertTrue(collector.conflicts().isEmpty());
    assertTrue(
        collector.inventory().validate().passed(), collector.inventory().validate().summary());
    assertFalse(collector.inventory().entries().isEmpty());
    assertTrue(
        collector.inventory().entries().stream()
            .anyMatch(entry -> "account.position.row".equals(entry.id)),
        "position row selection must be registered as a production control");
    assertTrue(
        collector.inventory().entries().stream()
            .anyMatch(entry -> "account.calendar.month.grid".equals(entry.id)));
    assertTrue(
        collector.inventory().entries().stream()
            .anyMatch(entry -> "account.calendar.year.grid".equals(entry.id)));
  }

  @Test
  void fullCalendarMonthGridRoutesDayClickThroughFixtureSink() {
    List<String> emitted = new ArrayList<String>();
    AccountCalendarViewV1 view =
        new AccountCalendarViewV1(
            1100, 760, AccountFixtureContentV1.calendar(false, false, emitted::add));
    UiRoot root = new UiRoot(view);
    final int[] observedActions = {0};
    root.setDataChainObserver(
        new UiDataChainObserverV1() {
          @Override
          public void mismatch(String code, String detail) {
            throw new AssertionError(code + ": " + detail);
          }

          @Override
          public void onFrame(UiRoot root, long frameRevision, Set<String> painted) {}

          @Override
          public void onAction(
              UiRoot root, UiNode node, org.sectorbourse.ui.UiDataChainBindingV1 binding) {
            observedActions[0]++;
          }
        });
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1100, 760), context);
    root.paint(context);
    UiNode grid = nodeBySimpleName(view, "MonthBody");
    assertTrue(grid != null && grid.bounds().isPositive());
    assertTrue(
        root.dispatchInput(
            UiInputEventV1.pointerDown(grid.bounds().x() + 20f, grid.bounds().y() + 100f, 0)));
    assertEquals(Collections.singletonList("sxb.account.calendar.day:74220"), emitted);
    assertEquals(1, observedActions[0], "month-grid pointer action must reach production observer");
  }

  @Test
  void monthCalendarExplainsMovementInsteadOfRepeatingFiveDayBlocksAndHistogram() {
    AccountCalendarViewV1 view =
        new AccountCalendarViewV1(
            1100, 760, AccountFixtureContentV1.calendar(false, false, ignored -> {}));
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1100f, 760f), context);
    root.paint(context);

    String painted = String.join("\n", context.texts());
    // 月历改版锁定三个互不重复的回答：日期表现金流、曲线看路径、归因解释来源。
    // 旧的五日卡同时包含错误的列标题和重复汇总，直方图则无法定位日期，均不得回到生产页。
    assertTrue(painted.contains("本月资金变化归因"), painted);
    assertTrue(painted.contains("已实现交易"), painted);
    assertTrue(painted.contains("股息收入"), painted);
    assertTrue(painted.contains("费用与借券"), painted);
    assertTrue(painted.contains("浮动估值及其他"), painted);
    assertFalse(painted.contains("日盈亏分布"), painted);
    assertFalse(painted.contains("01-05"), painted);
  }

  @Test
  void accountFixtureRoutesEveryInteractiveActionThroughTheSharedSink() {
    List<String> actual = new ArrayList<String>();
    AccountDashboardContentV1 dashboard =
        AccountFixtureContentV1.dashboard(AccountActivityModeV1.LEDGER, actual::add);
    for (AccountDashboardContentV1.PositionRowV1 row : dashboard.positions().rows()) {
      row.selectionAction().run();
    }
    dashboard.positions().filterListener().selected(0);
    dashboard.positions().filterListener().selected(1);
    dashboard.positions().filterListener().selected(2);
    dashboard.positions().footerAction().run();
    for (AccountDashboardContentV1.ActivityTabV1 tab : dashboard.activity().tabs()) {
      tab.activation().run();
    }

    AccountInspectorContentV1 wallet = AccountFixtureContentV1.walletInspector(actual::add);
    wallet.transfer().amountInput().listener().changed("1000");
    wallet.transfer().amountInput().listener().submitted("1000");
    for (AccountInspectorContentV1.ActionV1 preset : wallet.transfer().presets()) {
      preset.activation().run();
    }
    wallet.transfer().depositAction().activation().run();
    wallet.transfer().withdrawAction().activation().run();
    for (ReadOnlyDataContentV1.CalendarDayV1 day : wallet.calendar().days()) {
      day.activation().run();
    }
    wallet.calendar().openAction().activation().run();
    wallet.obligations().action().activation().run();

    AccountCalendarContentV1 month = AccountFixtureContentV1.calendar(false, false, actual::add);
    month.toolbar().scopeListener().selected(0);
    month.toolbar().scopeListener().selected(1);
    month.toolbar().previousAction().run();
    month.toolbar().nextAction().run();
    month.toolbar().metricListener().selected(0);
    month.toolbar().metricListener().selected(1);
    month.toolbar().closeAction().run();
    for (AccountCalendarContentV1.CellV1 day : ((AccountCalendarContentV1.MonthV1) month).days()) {
      day.activation().run();
    }
    AccountCalendarContentV1 year = AccountFixtureContentV1.calendar(true, false, actual::add);
    for (AccountCalendarContentV1.YearMonthV1 monthContent :
        ((AccountCalendarContentV1.YearV1) year).months()) {
      for (AccountCalendarContentV1.CellV1 day : monthContent.days()) {
        day.activation().run();
      }
    }

    assertTrue(actual.contains("sxb.account.position.select:preview-position-0"));
    assertTrue(actual.contains("sxb.account.positions.filter:long"));
    assertTrue(actual.contains("sxb.account.activity:fills"));
    assertTrue(actual.contains("sxb.wallet.amount.input"));
    assertTrue(actual.contains("sxb.account.wallet.preset:10k"));
    assertTrue(actual.contains("sxb.account.calendar.day:74220"));
    assertTrue(actual.contains("sxb.account.calendar.scope:year"));
    assertTrue(actual.contains("sxb.account.calendar.metric:percent"));
    assertTrue(actual.contains("sxb.account.repay.debt"));
    for (String action : actual) {
      assertTrue(
          UiProductionDataChainV1.handlesAction(action),
          "account fixture emitted unregistered action: " + action);
    }
    assertFalse(UiProductionDataChainV1.handlesAction("sxb.account.activity.period.toggle"));
  }

  @Test
  void fullCalendarBodiesDoNotPaintASecondPageSurfaceInsideHostArmor() {
    for (boolean year : new boolean[] {false, true}) {
      AccountCalendarViewV1 view =
          new AccountCalendarViewV1(
              1100, 760, AccountFixtureContentV1.calendar(year, false, ignored -> {}));
      UiRoot root = new UiRoot(view);
      UiFrameworkTestSupport.RecordingRenderContext context =
          new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
      root.layout(UiRect.viewport(1100f, 760f), context);
      root.paint(context);

      UiNode body = nodeBySimpleName(view, year ? "YearBody" : "MonthBody");
      assertTrue(body != null && body.bounds().isPositive());
      // 宿主 chart 区域已经绘制一级大面板；正文只负责内部月份/图表卡片。
      // 这里锁定“不能再用整个正文 bounds 画一块内框”，防止日历页再次出现框中框。
      assertTrue(
          context.chamferedFillBounds().stream().noneMatch(rect -> rect.equals(body.bounds())),
          (year ? "year" : "month") + " body must not repaint a full-size panel: " + body.bounds());
    }
  }

  @Test
  void accountActivityUsesStaticRetentionLimitsInsteadOfClickablePeriodButton() {
    AccountDashboardContentV1 dashboard =
        AccountFixtureContentV1.dashboard(AccountActivityModeV1.LEDGER, ignored -> {});
    AccountDashboardContentV1.ActivityV1 activity = dashboard.activity();
    assertEquals(200, AccountDashboardContentV1.ActivityV1.LEDGER_LIMIT);
    assertEquals(100, AccountDashboardContentV1.ActivityV1.FILL_LIMIT);
    assertEquals(100, AccountDashboardContentV1.ActivityV1.RISK_LIMIT);
    assertEquals("最近 200 条", activity.feedLimitLabel());

    AccountActivityPanelViewV1 panel = new AccountActivityPanelViewV1(activity);
    // 上限提示是静态文字，不能占用 Tab 顺序或进入焦点链，也不能伪装成可点击筛选按钮。
    assertEquals(2, panel.focusTargets().size());
    assertFalse(panel.focusTargets().stream().anyMatch(node -> node instanceof Button));
  }

  @Test
  void fullCalendarBackButtonInvokesRealContentAction() {
    AtomicInteger closeCount = new AtomicInteger();
    AccountCalendarViewV1 view =
        new AccountCalendarViewV1(1100, 760, calendarContent(closeCount::incrementAndGet));
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1100, 760), context);

    Button close = view.closeButton();
    UiRect bounds = close.bounds();
    assertTrue(bounds.isPositive(), "calendar back button must own a real hit rectangle");
    float x = bounds.x() + bounds.width() * 0.5f;
    float y = bounds.y() + bounds.height() * 0.5f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(x, y, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(x, y, 0)));
    assertEquals(
        1, closeCount.get(), "back button must invoke the presenter close callback exactly once");
  }

  @Test
  void fullCalendarToolbarControlsDoNotOverlapAtProductionWidths() {
    for (int width : new int[] {760, 1100, 1400}) {
      AccountCalendarViewV1 view = new AccountCalendarViewV1(width, 760, calendarContent(() -> {}));
      UiRoot root = new UiRoot(view);
      UiFrameworkTestSupport.RecordingRenderContext context =
          new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
      root.layout(UiRect.viewport(width, 760), context);

      List<UiRect> toolbar = new ArrayList<UiRect>();
      for (UiNode target : view.focusTargets()) {
        if (target instanceof Button || target instanceof Tabs) {
          UiRect bounds = target.bounds();
          assertTrue(
              bounds.x() >= 0f
                  && bounds.y() >= 0f
                  && bounds.right() <= width
                  && bounds.bottom() <= 760f,
              "toolbar control escaped calendar bounds at " + width + ": " + bounds);
          toolbar.add(bounds);
        }
      }
      assertTrue(toolbar.size() >= 5, "calendar toolbar controls are missing");
      for (int first = 0; first < toolbar.size(); first++) {
        for (int second = first + 1; second < toolbar.size(); second++) {
          assertFalse(
              overlaps(toolbar.get(first), toolbar.get(second)),
              "calendar toolbar controls overlap at "
                  + width
                  + ": "
                  + toolbar.get(first)
                  + " / "
                  + toolbar.get(second));
        }
      }
    }
  }

  @Test
  void accountDashboardRiskScaleAndSparklineUseRealPolicyAndSeries() {
    AccountDashboardContentV1 content =
        AccountFixtureContentV1.dashboard(AccountActivityModeV1.LEDGER, ignored -> {});
    assertEquals(0.115f, content.risk().liquidationProgress(), 0.0001f);
    assertEquals(0.150f, content.risk().maintenanceProgress(), 0.0001f);
    assertEquals(0.175f, content.risk().warningProgress(), 0.0001f);
    AccountDashboardViewV1 view = new AccountDashboardViewV1(1366, 768, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1366, 768), context);
    root.paint(context);
    assertFalse(
        context.lineSegments().isEmpty(),
        "account sparkline must receive smoothed geometry from the shared MetricStrip rules");
    assertTrue(
        context.fills().stream()
            .anyMatch(
                value ->
                    value.contains(Integer.toHexString(UiTheme.defaults().colors().warning()))),
        "risk threshold marks and legend must expose semantic warning color");
  }

  @Test
  void selectedPositionCompanyNameKeepsInnerPaddingFromRowOutline() {
    List<String> emittedActions = new ArrayList<String>();
    AccountDashboardContentV1 content =
        AccountFixtureContentV1.dashboard(AccountActivityModeV1.LEDGER, emittedActions::add);
    AccountDashboardViewV1 view = new AccountDashboardViewV1(1366, 768, content);
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1366, 768), context);
    root.paint(context);
    UiNode rows = nodeBySimpleName(view, "AccountPositionRowsViewV1");
    assertTrue(rows != null && rows.bounds().isPositive(), "position rows node must be retained");
    UiRect companyText = null;
    List<String> painted = context.texts();
    List<UiRect> bounds = context.textBounds();
    for (int index = 0; index < painted.size(); index++) {
      if (painted.get(index).startsWith("天工集团:")) {
        companyText = bounds.get(index);
        break;
      }
    }
    assertTrue(companyText != null, "selected company name must be painted");
    // 选中行框从 rows 节点边界内缩 1px；首列文字再内缩 8px，保留至少 6px 可见间隙，
    // 防止圆角描边压到公司名左缘。
    assertTrue(
        companyText.x() >= rows.bounds().x() + 6f,
        companyText + " must stay inside selected row outline " + rows.bounds());
    float rowX = rows.bounds().x() + 16f;
    float rowY = rows.bounds().y() + 16f;
    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(rowX, rowY, 0)));
    root.dispatchInput(UiInputEventV1.pointerUp(rowX, rowY, 0));
    assertEquals(
        Collections.singletonList("sxb.account.position.select:preview-position-0"),
        emittedActions);
  }

  @Test
  void positionRowSelectionCancelsOutsideReleaseAndKeepsExplicitPressSemantics() {
    List<String> emittedActions = new ArrayList<String>();
    AccountDashboardContentV1 content =
        AccountFixtureContentV1.dashboard(AccountActivityModeV1.LEDGER, emittedActions::add);
    AccountDashboardViewV1 view = new AccountDashboardViewV1(1366, 768, content);
    UiRoot root = new UiRoot(view);
    final int[] observedActions = {0};
    root.setDataChainObserver(
        new UiDataChainObserverV1() {
          @Override
          public void mismatch(String code, String detail) {
            throw new AssertionError(code + ": " + detail);
          }

          @Override
          public void onFrame(UiRoot root, long frameRevision, Set<String> painted) {}

          @Override
          public void onAction(
              UiRoot root, UiNode node, org.sectorbourse.ui.UiDataChainBindingV1 binding) {
            observedActions[0]++;
          }
        });
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(1366f, 768f), context);
    UiNode rows = nodeBySimpleName(view, "AccountPositionRowsViewV1");
    assertTrue(rows != null && rows.bounds().isPositive(), "position rows node must be retained");
    float rowX = rows.bounds().x() + 16f;
    float rowY = rows.bounds().y() + 16f;

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(rowX, rowY, 0)));
    assertTrue(emittedActions.isEmpty(), "press must not commit until release inside the row");
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(rowX, rows.bounds().bottom() + 40f, 0)));
    assertTrue(emittedActions.isEmpty(), "release outside the pressed row must cancel");
    assertEquals(0, observedActions[0], "cancelled row click must not enter action evidence");

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(rowX, rowY, 0)));
    assertTrue(root.releasePointerCapture());
    assertFalse(root.dispatchInput(UiInputEventV1.pointerUp(rowX, rowY, 0)));
    assertTrue(emittedActions.isEmpty(), "lost pointer capture must discard the pending row");
    assertEquals(0, observedActions[0], "lost pointer capture must not enter action evidence");

    assertTrue(root.dispatchInput(UiInputEventV1.pointerDown(rowX, rowY, 0)));
    assertTrue(root.dispatchInput(UiInputEventV1.pointerUp(rowX, rowY, 0)));
    assertEquals(
        Collections.singletonList("sxb.account.position.select:preview-position-0"),
        emittedActions);
    assertEquals(1, observedActions[0], "completed position-row selection must reach observer");
  }

  private static UiNode nodeBySimpleName(UiNode root, String simpleName) {
    if (root.getClass().getSimpleName().equals(simpleName)) {
      return root;
    }
    if (root instanceof UiContainer) {
      for (UiNode child : ((UiContainer) root).children()) {
        UiNode match = nodeBySimpleName(child, simpleName);
        if (match != null) {
          return match;
        }
      }
    }
    return null;
  }

  private static void layout(UiNode view, int width, int height) {
    UiRoot root = new UiRoot(view);
    UiFrameworkTestSupport.RecordingRenderContext context =
        new UiFrameworkTestSupport.RecordingRenderContext(UiTheme.defaults());
    root.layout(UiRect.viewport(width, height), context);
    root.paint(context);
  }

  private static AccountInspectorContentV1 inspectorContent(boolean enabled) {
    TradingFormContentV1.TextInputSpecV1 input =
        new TradingFormContentV1.TextInputSpecV1(
            "wallet-amount-input",
            "1000",
            "0",
            TextInputStateV1.ModeV1.POSITIVE_INTEGER,
            enabled,
            new TradingFormContentV1.TextInputListenerV1() {
              @Override
              public void changed(String value) {}

              @Override
              public void submitted(String value) {}

              @Override
              public void cancelled() {}
            },
            null);
    AccountInspectorContentV1.TransferV1 transfer =
        new AccountInspectorContentV1.TransferV1(
            "Transfer",
            "Avail",
            "100",
            "cr",
            input,
            Arrays.asList(
                action("account-wallet-preset-1k", "1K"),
                action("account-wallet-preset-10k", "10K"),
                action("account-wallet-preset-all", "All")),
            action("wallet-deposit-submit", "Deposit"),
            action("wallet-withdraw-submit", "Withdraw"));
    List<ReadOnlyDataContentV1.CalendarDayV1> days =
        new ArrayList<ReadOnlyDataContentV1.CalendarDayV1>();
    for (int day = 1; day <= 30; day++) {
      days.add(
          new ReadOnlyDataContentV1.CalendarDayV1(
              day,
              day + "\n" + (day <= 26 ? "+1.0K" : "--"),
              ReadOnlyDataContentV1.ToneV1.TEXT,
              day <= 26,
              day == 26,
              () -> {}));
    }
    AccountInspectorContentV1.CalendarV1 calendar =
        new AccountInspectorContentV1.CalendarV1(
            "Calendar",
            "206-03",
            UiSemanticToneV1.POSITIVE,
            days,
            Collections.singletonList(
                new AccountInspectorContentV1.NoticeV1(
                    "Today", "Close", "16:00", UiSemanticToneV1.ACCENT)),
            action("open-trading-calendar", "Open"));
    AccountInspectorContentV1.ObligationsV1 obligations =
        new AccountInspectorContentV1.ObligationsV1(
            "Due",
            Collections.singletonList(
                new UiProgressPanelContentV1.RowV1("Loan", "100", 0f, UiSemanticToneV1.WARNING)),
            action("account-repay-debt", "Repay"));
    return new AccountInspectorContentV1(transfer, calendar, obligations);
  }

  private static AccountCalendarContentV1 calendarContent(Runnable closeAction) {
    AccountCalendarContentV1.ToolbarV1 toolbar =
        new AccountCalendarContentV1.ToolbarV1(
            Arrays.asList("Month", "Year"),
            0,
            index -> {},
            "<",
            true,
            () -> {},
            "206-03",
            ">",
            false,
            () -> {},
            Arrays.asList("Amount", "Percent"),
            0,
            index -> {},
            "Back",
            closeAction);
    List<AccountCalendarContentV1.CellV1> cells = new ArrayList<AccountCalendarContentV1.CellV1>();
    for (int day = 1; day <= 30; day++) {
      cells.add(
          new AccountCalendarContentV1.CellV1(
              day,
              Integer.toString(day),
              "",
              UiSemanticToneV1.MUTED,
              false,
              day == 1,
              true,
              () -> {}));
    }
    List<AccountCalendarContentV1.ContributionV1> contributions =
        Arrays.asList(
            new AccountCalendarContentV1.ContributionV1("Trading", "0", 0f, UiSemanticToneV1.TEXT),
            new AccountCalendarContentV1.ContributionV1("Dividend", "0", 0f, UiSemanticToneV1.TEXT),
            new AccountCalendarContentV1.ContributionV1("Fees", "0", 0f, UiSemanticToneV1.TEXT),
            new AccountCalendarContentV1.ContributionV1(
                "Valuation", "0", 0f, UiSemanticToneV1.TEXT));
    return new AccountCalendarContentV1.MonthV1(
        toolbar,
        false,
        cells,
        new AccountCalendarContentV1.CumulativeChartV1(
            "Cumulative", "+0", UiSemanticToneV1.TEXT, Arrays.asList(0f, 1f), "01", "01", "02", 0),
        new AccountCalendarContentV1.AttributionV1(
            "Attribution", "Event flows plus mark-to-market residual", contributions));
  }

  private static AccountInspectorContentV1.ActionV1 action(String id, String label) {
    return new AccountInspectorContentV1.ActionV1(
        id, label, true, false, ReadOnlyDataContentV1.ToneV1.MUTED, () -> {});
  }

  private static boolean overlaps(UiRect first, UiRect second) {
    float overlapWidth = Math.min(first.right(), second.right()) - Math.max(first.x(), second.x());
    float overlapHeight =
        Math.min(first.bottom(), second.bottom()) - Math.max(first.y(), second.y());
    return overlapWidth > 0.5f && overlapHeight > 0.5f;
  }
}
