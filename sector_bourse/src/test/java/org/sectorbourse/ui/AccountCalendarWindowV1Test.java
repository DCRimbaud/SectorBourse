/*
 * 测试职责：验证账户日历只会在真实存在的 360 日游戏历月份间移动。
 * 边界：纯坐标测试，不读取游戏时钟、存档或账户资金。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class AccountCalendarWindowV1Test {
  private static final long TODAY = 206L * 360L + 2L * 30L + 25L;

  @Test
  void firstOpenAlignsToCurrentCampaignMonthAndDay() {
    AccountCalendarWindowV1 window =
        AccountCalendarWindowV1.normalize(
            AccountCalendarWindowV1.UNINITIALIZED_DAY, 1, Long.MIN_VALUE, TODAY);
    assertEquals(206L, window.cycle());
    assertEquals(3, window.month());
    assertEquals(TODAY, window.selectedDay());
    assertEquals(TODAY - 25L, window.monthStartDay());
    assertFalse(window.canShiftNext(TODAY));
  }

  @Test
  void monthShiftCrossesYearBoundaryAndStopsAtCurrentOrOriginMonth() {
    AccountCalendarWindowV1 origin = AccountCalendarWindowV1.normalize(0L, 1, 0L, TODAY);
    assertEquals(origin, origin.shift(-1, TODAY));

    AccountCalendarWindowV1 firstMonthOfLaterYear =
        AccountCalendarWindowV1.normalize(5L, 1, 5L * 360L, TODAY);
    AccountCalendarWindowV1 previous = firstMonthOfLaterYear.shift(-1, TODAY);
    assertEquals(4L, previous.cycle());
    assertEquals(12, previous.month());
    assertEquals(AccountCalendarWindowV1.UNINITIALIZED_DAY, previous.selectedDay());

    AccountCalendarWindowV1 latest = AccountCalendarWindowV1.normalize(206L, 3, TODAY, TODAY);
    assertEquals(latest.cycle(), latest.shift(1, TODAY).cycle());
    assertEquals(latest.month(), latest.shift(1, TODAY).month());
  }

  @Test
  void decemberToJanuaryShiftFollowsRealCampaignYearBoundary() {
    long today = 207L * 360L + 10L;
    AccountCalendarWindowV1 december =
        AccountCalendarWindowV1.normalize(206L, 12, 206L * 360L + 359L, today);
    AccountCalendarWindowV1 january = december.shift(1, today);

    assertEquals(207L, january.cycle());
    assertEquals(1, january.month());
    assertEquals(AccountCalendarWindowV1.UNINITIALIZED_DAY, january.selectedDay());
    assertEquals(207L * 360L, january.monthStartDay());
    assertEquals(AccountCalendarWindowV1.UNINITIALIZED_DAY, january.shift(1, today).selectedDay());
  }

  @Test
  void yearBoundaryNormalizesToTheNewCampaignMonth() {
    AccountCalendarWindowV1 lastDayOf206 =
        AccountCalendarWindowV1.normalize(
            AccountCalendarWindowV1.UNINITIALIZED_DAY,
            1,
            AccountCalendarWindowV1.UNINITIALIZED_DAY,
            206L * 360L + 359L);
    AccountCalendarWindowV1 firstDayOf207 =
        AccountCalendarWindowV1.normalize(
            AccountCalendarWindowV1.UNINITIALIZED_DAY,
            1,
            AccountCalendarWindowV1.UNINITIALIZED_DAY,
            207L * 360L);

    assertEquals(206L, lastDayOf206.cycle());
    assertEquals(12, lastDayOf206.month());
    assertEquals(206L * 360L + 359L, lastDayOf206.selectedDay());
    assertEquals(207L, firstDayOf207.cycle());
    assertEquals(1, firstDayOf207.month());
    assertEquals(207L * 360L, firstDayOf207.selectedDay());
  }

  @Test
  void futureMonthIsClampedAndSelectionMustStayInsideWindow() {
    AccountCalendarWindowV1 future = AccountCalendarWindowV1.normalize(207L, 1, 207L * 360L, TODAY);
    assertEquals(206L, future.cycle());
    assertEquals(3, future.month());
    assertEquals(AccountCalendarWindowV1.UNINITIALIZED_DAY, future.selectedDay());

    AccountCalendarWindowV1 window =
        AccountCalendarWindowV1.normalize(206L, 2, Long.MIN_VALUE, TODAY);
    AccountCalendarWindowV1 selected = window.select(206L * 360L + 30L + 10L, TODAY);
    assertEquals(206L * 360L + 30L + 10L, selected.selectedDay());
    assertEquals(selected, selected.select(TODAY, TODAY));
    assertEquals(selected, selected.select(window.monthStartDay() - 1L, TODAY));
    assertTrue(selected.canShiftNext(TODAY));
  }

  @Test
  void selectAcrossMonthsRebasesWindowToClickedGameDay() {
    long today = 206L * 360L + 45L;
    AccountCalendarWindowV1 current =
        AccountCalendarWindowV1.normalize(206L, 2, Long.MIN_VALUE, today);

    AccountCalendarWindowV1 previousYearMonth =
        current.selectAcrossMonths(205L * 360L + 9L * 30L + 17L, today);
    assertEquals(205L, previousYearMonth.cycle());
    assertEquals(10, previousYearMonth.month());
    assertEquals(205L * 360L + 9L * 30L + 17L, previousYearMonth.selectedDay());

    AccountCalendarWindowV1 sameYearEarlierMonth =
        current.selectAcrossMonths(206L * 360L + 8L, today);
    assertEquals(206L, sameYearEarlierMonth.cycle());
    assertEquals(1, sameYearEarlierMonth.month());
    assertEquals(206L * 360L + 8L, sameYearEarlierMonth.selectedDay());

    AccountCalendarWindowV1 future = current.selectAcrossMonths(today + 1L, today);
    assertEquals(206L, future.cycle());
    assertEquals(2, future.month());
    assertEquals(AccountCalendarWindowV1.UNINITIALIZED_DAY, future.selectedDay());
  }
}
