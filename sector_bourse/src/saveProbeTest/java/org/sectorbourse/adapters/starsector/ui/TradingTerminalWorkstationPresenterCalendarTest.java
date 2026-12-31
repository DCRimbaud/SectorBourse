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
    CompanyFinancialProjectionReadViewV1.QuarterBarV1 first =
        new CompanyFinancialProjectionReadViewV1.QuarterBarV1(0L, 89L, 300L, 200L, 100L);
    CompanyFinancialProjectionReadViewV1.QuarterBarV1 second =
        new CompanyFinancialProjectionReadViewV1.QuarterBarV1(1L, 179L, 330L, 200L, 130L);
    List<CompanyFinancialProjectionReadViewV1.QuarterBarV1> bars = Arrays.asList(first, second);

    assertEquals(30d, TradingTerminalWorkstationPresenterV1.periodGrowthPercent(130L, 100L));
    assertEquals(
        org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1.ToneV1.POSITIVE,
        TradingTerminalWorkstationPresenterV1.periodGrowthTone(30d, 130L, 100L));
    assertEquals(
        org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1.ToneV1.NEGATIVE,
        TradingTerminalWorkstationPresenterV1.periodGrowthTone(-20d, 80L, 100L));
    assertNull(TradingTerminalWorkstationPresenterV1.periodGrowthPercent(50L, 0L));
    assertEquals(second, TradingTerminalWorkstationPresenterV1.quarterBarByIndex(bars, 1L));
    assertNull(TradingTerminalWorkstationPresenterV1.quarterBarByIndex(bars, 2L));
    assertEquals("+30.0%", TradingTerminalWorkstationPresenterV1.compactGrowthPercent(30d));
    assertEquals("-20.0%", TradingTerminalWorkstationPresenterV1.compactGrowthPercent(-20d));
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
        "206-12-30",
        TradingTerminalWorkstationPresenterV1.accountActivityTime(lastDayOf206, 3L, false));
    assertEquals(
        "12-30  T03",
        TradingTerminalWorkstationPresenterV1.accountActivityTime(lastDayOf206, 3L, true));
    assertEquals(
        "207-01-01",
        TradingTerminalWorkstationPresenterV1.accountActivityTime(firstDayOf207, 0L, false));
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
  void accountTrailingCurveOnlyUsesCommittedDaysInsideRollingNinetyDayWindow() {
    long currentDay = 206L * 360L + 34L;
    List<AccountDailyHistoryEntryV1> history =
        Arrays.asList(
            daily(currentDay - 90L, 9_000_000L),
            daily(currentDay - 89L, 10_000L),
            daily(currentDay - 2L, -2_000L),
            daily(currentDay, 5_000L),
            daily(currentDay + 1L, 99_000L));
    List<Float> curve =
        TradingTerminalWorkstationPresenterV1.accountTrailingAssetCurve(history, currentDay);
    assertEquals(90, curve.size());
    assertEquals(1.0f, curve.get(0));
    assertEquals(1.0f, curve.get(86));
    assertEquals(0.8f, curve.get(87));
    assertEquals(0.8f, curve.get(88));
    assertEquals(1.3f, curve.get(89));
    assertTrue(
        TradingTerminalWorkstationPresenterV1.accountTrailingAssetCurve(history, -1L).isEmpty());
    assertTrue(
        TradingTerminalWorkstationPresenterV1.accountTrailingAssetCurve(
                Arrays.<AccountDailyHistoryEntryV1>asList(daily(currentDay - 100L, 1L)), currentDay)
            .isEmpty());
  }

  private static AccountDailyHistoryEntryV1 daily(long gameDay, long netPnlMinorDelta) {
    return new AccountDailyHistoryEntryV1(gameDay, 0L, 0L, 0L, netPnlMinorDelta, 1L);
  }

  @Test
  void companySparklineCollapsesSameDayTicksAndKeepsLatestNinetyDays() {
    List<CommittedPriceSampleV1> source = new ArrayList<CommittedPriceSampleV1>();
    for (int day = 0; day < 99; day++) {
      for (int tick = 0; tick < 2; tick++) {
        source.add(new CommittedPriceSampleV1(day, tick, Price.ofRaw((long) day * 10L + tick)));
      }
    }
    float[] trend =
        TradingTerminalWorkstationPresenterV1.buildCompanyPriceSparkline(source, 99L, 9_999L);
    assertEquals(90, trend.length);
    assertEquals(101f, trend[0]);
    assertEquals(111f, trend[1]);
    assertEquals(9_999f, trend[trend.length - 1]);
  }
}
