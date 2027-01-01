/*
 * 测试职责：验证交易终端跨日、跨月、跨季度和跨周期时不会丢失或错算日期信息。
 * 边界：只调用纯展示格式化函数，不启动游戏、不读取正式存档或提交交易。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.ui.framework.AccountDashboardContentV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.AccountDailyHistoryEntryV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyFinancialProjectionReadViewV1;

/** 工作台日期与季度标签的跨周期回归测试。 */
final class TradingTerminalWorkstationPresenterCalendarTest {
  @Test
  void quarterTrendLabelsKeepCycleInformationAcrossNewYear() {
    CompanyFinancialProjectionReadViewV1.QuarterBarV1 year206Q4 =
        new CompanyFinancialProjectionReadViewV1.QuarterBarV1(
            206L * 4L + 3L, 206L * 360L + 359L, 300L, 200L, 100L);
    CompanyFinancialProjectionReadViewV1.QuarterBarV1 year207Q1 =
        new CompanyFinancialProjectionReadViewV1.QuarterBarV1(
            207L * 4L, 207L * 360L, 320L, 210L, 110L);

    assertEquals(
        "206 Q4", TradingTerminalWorkstationPresenterV1.companyQuarterPeriodLabel(year206Q4));
    assertEquals(
        "207 Q1", TradingTerminalWorkstationPresenterV1.companyQuarterPeriodLabel(year207Q1));
  }

  @Test
  void quarterComparisonUsesRelativeGrowthInsteadOfAbsoluteProfitSign() {
    // 增长方向只比较相对比例：即使两个季度都盈利，利润下降也必须是 NEGATIVE。
    // 基期为零时百分比没有数学意义，保留 null 并只按绝对变化方向给色，不能伪造 0%。
    assertEquals(30d, TradingTerminalWorkstationPresenterV1.periodGrowthPercent(130L, 100L));
    assertEquals(
        org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1.ToneV1.POSITIVE,
        TradingTerminalWorkstationPresenterV1.periodGrowthTone(30d, 130L, 100L));
    assertEquals(
        org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1.ToneV1.NEGATIVE,
        TradingTerminalWorkstationPresenterV1.periodGrowthTone(-20d, 80L, 100L));
    assertNull(TradingTerminalWorkstationPresenterV1.periodGrowthPercent(50L, 0L));
    assertEquals(
        org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1.ToneV1.POSITIVE,
        TradingTerminalWorkstationPresenterV1.periodGrowthTone(null, 50L, 0L));
    assertEquals(
        org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1.ToneV1.NEGATIVE,
        TradingTerminalWorkstationPresenterV1.periodGrowthTone(null, -50L, 0L));
    assertEquals(
        org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1.ToneV1.INFO,
        TradingTerminalWorkstationPresenterV1.periodGrowthTone(null, 0L, 0L));
    // 大额增长改用整数百分比，避免 "+123.4%" 在窄列中挤占金额列；普通幅度仍保留一位小数。
    assertEquals("+30.0%", TradingTerminalWorkstationPresenterV1.compactGrowthPercent(30d));
    assertEquals("-20.0%", TradingTerminalWorkstationPresenterV1.compactGrowthPercent(-20d));
    assertEquals("+130%", TradingTerminalWorkstationPresenterV1.compactGrowthPercent(130d));
  }

  @Test
  void orderAndAllHistoryDatesRetainCycleAtYearBoundary() {
    long lastDayOf206 = 206L * 360L + 359L;
    long firstDayOf207 = 207L * 360L;

    assertEquals(
        "206-12-30", TradingTerminalWorkstationPresenterV1.ordersCompactGameDay(lastDayOf206));
    assertEquals(
        "207-01-01", TradingTerminalWorkstationPresenterV1.ordersCompactGameDay(firstDayOf207));
    assertEquals(
        "206-12-30  T03",
        TradingTerminalWorkstationPresenterV1.accountActivityTime(lastDayOf206, 3L));
    assertEquals(
        "207-01-01  T00",
        TradingTerminalWorkstationPresenterV1.accountActivityTime(firstDayOf207, 0L));
  }

  @Test
  void accountActivityFeedKeepsNewestPrefixInsideIndependentLimits() {
    List<Integer> newestFirst = new ArrayList<Integer>();
    for (int index = 0; index < 260; index++) {
      newestFirst.add(Integer.valueOf(index));
    }
    List<Integer> ledger =
        TradingTerminalWorkstationPresenterV1.activityFeedWindow(
            newestFirst, AccountDashboardContentV1.ActivityV1.LEDGER_LIMIT);
    List<Integer> fills =
        TradingTerminalWorkstationPresenterV1.activityFeedWindow(
            newestFirst, AccountDashboardContentV1.ActivityV1.FILL_LIMIT);
    assertEquals(200, ledger.size());
    assertEquals(Integer.valueOf(0), ledger.get(0));
    assertEquals(Integer.valueOf(199), ledger.get(199));
    assertEquals(100, fills.size());
    assertEquals(Integer.valueOf(0), fills.get(0));
    assertEquals(Integer.valueOf(99), fills.get(99));
    assertEquals(260, newestFirst.size());
    assertTrue(
        TradingTerminalWorkstationPresenterV1.activityFeedWindow(
                Arrays.asList(Integer.valueOf(7)), 100)
            .contains(Integer.valueOf(7)));
  }

  @Test
  void compactMonthDayFormattingDoesNotDependOnCycleDigitWidth() {
    assertEquals(
        "01-30", TradingTerminalWorkstationPresenterV1.accountShortGameDate(10L * 360L + 29L));
    assertEquals(
        "12-30", TradingTerminalWorkstationPresenterV1.accountShortGameDate(206L * 360L + 359L));
    assertEquals("01-01", TradingTerminalWorkstationPresenterV1.accountShortGameDate(207L * 360L));
    assertEquals("01-01", TradingTerminalWorkstationPresenterV1.accountShortGameDate(1000L * 360L));
    assertEquals(
        "01-30", TradingTerminalWorkstationPresenterV1.accountShortGameDate(207L * 360L + 29L));
  }

  @Test
  void chartDateLabelsUseFixedThirtyDayMonthsAcrossYearBoundary() {
    long cycle206 = 206L * 360L;
    long cycle207 = 207L * 360L;

    assertEquals("206-01-30", TradingTerminalSessionPresenterV1.campaignDateText(cycle206 + 29L));
    assertEquals("206-02-01", TradingTerminalSessionPresenterV1.campaignDateText(cycle206 + 30L));
    assertEquals("206-12-30", TradingTerminalSessionPresenterV1.campaignDateText(cycle206 + 359L));
    assertEquals("207-01-01", TradingTerminalSessionPresenterV1.campaignDateText(cycle207));
    assertEquals(
        "1000-03-01", TradingTerminalSessionPresenterV1.campaignDateText(1000L * 360L + 60L));
  }

  @Test
  void accountTrailingCurveStartsAtEarliestObservedDayInsideTwoYearWindow() {
    long currentDay = 206L * 360L + 34L;
    List<AccountDailyHistoryEntryV1> history =
        Arrays.asList(
            daily(currentDay - 721L, 88_000L),
            daily(currentDay - 90L, 10_000L),
            daily(currentDay - 89L, 10_000L),
            daily(currentDay - 2L, -2_000L),
            daily(currentDay, 5_000L),
            daily(currentDay + 1L, 99_000L));
    float[] curve =
        TradingTerminalWorkstationPresenterV1.accountTrailingAssetCurve(history, currentDay);
    // 当前日为窗口末日；最早有效观察日是 currentDay-90，因此曲线有 91 个自然日位置，
    // 不再在真实历史之前补零冒充完整窗口。窗口外一天与未来一天都必须被排除。
    assertEquals(91, curve.length);
    assertEquals(1.0f, curve[0]);
    assertEquals(2.0f, curve[1]);
    assertEquals(1.8f, curve[88]);
    assertEquals(1.8f, curve[89]);
    assertEquals(2.3f, curve[90]);
    assertEquals(
        0,
        TradingTerminalWorkstationPresenterV1.accountTrailingAssetCurve(
                Arrays.<AccountDailyHistoryEntryV1>asList(daily(currentDay - 721L, 1L)), currentDay)
            .length);
    assertEquals(
        0, TradingTerminalWorkstationPresenterV1.accountTrailingAssetCurve(history, -1L).length);
    // 单日单点不能构成折线；这是生产构造器 2..720 点契约的边界，必须在此提前返回空。
    assertEquals(
        0,
        TradingTerminalWorkstationPresenterV1.accountTrailingAssetCurve(
                Arrays.<AccountDailyHistoryEntryV1>asList(daily(currentDay, 1L)), currentDay)
            .length);
  }

  private static AccountDailyHistoryEntryV1 daily(long gameDay, long netPnlMinorDelta) {
    return new AccountDailyHistoryEntryV1(gameDay, 0L, 0L, 0L, netPnlMinorDelta, 1L);
  }

  @Test
  void companySparklineCollapsesSameDayTicksAndKeepsLatestTwoYears() {
    List<CommittedPriceSampleV1> source = new ArrayList<CommittedPriceSampleV1>();
    for (int day = 0; day < 99; day++) {
      for (int tick = 0; tick < 2; tick++) {
        source.add(new CommittedPriceSampleV1(day, tick, Price.ofRaw((long) day * 10L + tick)));
      }
    }
    float[] trend =
        TradingTerminalWorkstationPresenterV1.buildCompanyPriceSparkline(source, 99L, 9_999L);
    // 99 个历史交易日都落在两年窗口内，再加当日清洁价共 100 点；同日只保留最后 tick。
    assertEquals(100, trend.length);
    assertEquals(1f, trend[0]);
    assertEquals(11f, trend[1]);
    assertEquals(9_999f, trend[trend.length - 1]);

    List<CommittedPriceSampleV1> longHistory = new ArrayList<CommittedPriceSampleV1>();
    for (int day = 0; day < 730; day++) {
      longHistory.add(new CommittedPriceSampleV1(day, 0, Price.ofRaw(day * 10L + 1L)));
    }
    float[] capped =
        TradingTerminalWorkstationPresenterV1.buildCompanyPriceSparkline(
            longHistory, 730L, 99_999L);
    // 超过 720 点时必须砍掉最旧历史而不是继续扩张；末日清洁价占用一个位置后，
    // 保留 day 11..729 共 719 个历史交易日和当前日，整段必须按“旧 → 新 → 当前日”排列。
    assertEquals(720, capped.length);
    assertEquals(111f, capped[0]);
    assertEquals(121f, capped[1]);
    assertEquals(7_291f, capped[718]);
    assertEquals(99_999f, capped[719]);

    // 同一天内多个 tick 去重后只剩单点，不能穿成趋势，必须与账户曲线一样返回空。
    List<CommittedPriceSampleV1> sameDayOnly =
        Arrays.asList(
            new CommittedPriceSampleV1(9L, 0, Price.ofRaw(100L)),
            new CommittedPriceSampleV1(9L, 1, Price.ofRaw(101L)));
    assertEquals(
        0,
        TradingTerminalWorkstationPresenterV1.buildCompanyPriceSparkline(sameDayOnly, 9L, 101L)
            .length);
  }
}
