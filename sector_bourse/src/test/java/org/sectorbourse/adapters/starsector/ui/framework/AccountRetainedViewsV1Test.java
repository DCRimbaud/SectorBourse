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
import org.junit.jupiter.api.Test;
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
  void logicalFontKeysResolveRequestedPixelSizeAndWeight() {
    UiLogicalFontV1.SpecV1 small = UiLogicalFontV1.resolve("default11");
    UiLogicalFontV1.SpecV1 strong = UiLogicalFontV1.resolve("default14bold");
    assertEquals(11, small.pixelSize());
    assertFalse(small.bold());
    assertEquals(14, strong.pixelSize());
    assertTrue(strong.bold());
  }

  @Test
  void accountInspectorAndCalendarBindRegisteredProductionContracts() {
    UiDataChainCollectorV1 collector = new UiDataChainCollectorV1();
    UiProductionDataChainV1.Scope scope = UiProductionDataChainV1.collect(collector);
    try {
      new AccountInspectorViewV1(430, 900, inspectorContent(false));
      new AccountCalendarViewV1(1100, 760, calendarContent());
    } finally {
      scope.close();
    }
    assertTrue(collector.conflicts().isEmpty());
    assertTrue(
        collector.inventory().validate().passed(), collector.inventory().validate().summary());
    assertFalse(collector.inventory().entries().isEmpty());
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

  private static AccountCalendarContentV1 calendarContent() {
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
            index -> {});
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
    List<AccountCalendarContentV1.DayBlockV1> blocks =
        new ArrayList<AccountCalendarContentV1.DayBlockV1>();
    for (int index = 0; index < 6; index++) {
      blocks.add(
          new AccountCalendarContentV1.DayBlockV1(
              index + "", "0 Up / 0 Down", "0", 0f, UiSemanticToneV1.TEXT));
    }
    return new AccountCalendarContentV1.MonthV1(
        toolbar,
        false,
        cells,
        Arrays.asList("01-05", "06-10", "11-15", "16-20", "21-25", "26-30"),
        blocks,
        new AccountCalendarContentV1.CumulativeChartV1(
            "Cumulative", "+0", UiSemanticToneV1.TEXT, Arrays.asList(0f, 1f), "01", "01", "02"),
        new AccountCalendarContentV1.DistributionV1(
            "Distribution",
            Collections.singletonList(
                new AccountCalendarContentV1.DistributionBarV1("0", 0, UiSemanticToneV1.TEXT))));
  }

  private static AccountInspectorContentV1.ActionV1 action(String id, String label) {
    return new AccountInspectorContentV1.ActionV1(
        id, label, true, false, ReadOnlyDataContentV1.ToneV1.MUTED, () -> {});
  }
}
