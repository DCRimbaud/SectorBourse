/*
 * 测试职责：验证交易终端跨日、跨月、跨季度和跨周期时不会丢失或错算日期信息。
 * 边界：只调用纯展示格式化函数，不启动游戏、不读取正式存档或提交交易。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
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
}
