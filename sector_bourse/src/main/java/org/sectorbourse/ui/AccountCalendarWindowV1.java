/*
 * 职责：把账户交易日历的周期、月份和选中日夹紧到真实存在的 Starsector 游戏月份。
 * 边界：只做日历坐标运算，不读取游戏对象、不格式化金额、不修改业务或账务状态。
 * 失败语义：负周期、越界月份和未来日期在归一化时拒绝或夹紧，不产生不存在的日期。
 */
package org.sectorbourse.ui;

import java.util.Objects;

/** 不可变的账户日历显示窗口；每游戏年 12 个月、每月固定 30 日。 */
public final class AccountCalendarWindowV1 {
  public static final long UNINITIALIZED_DAY = Long.MIN_VALUE;
  public static final int MONTHS_PER_YEAR = 12;
  public static final int DAYS_PER_MONTH = 30;
  public static final int DAYS_PER_YEAR = MONTHS_PER_YEAR * DAYS_PER_MONTH;

  private final long cycle;
  private final int month;
  private final long selectedDay;

  private AccountCalendarWindowV1(long cycle, int month, long selectedDay) {
    this.cycle = cycle;
    this.month = month;
    this.selectedDay = selectedDay;
  }

  public long cycle() {
    return cycle;
  }

  public int month() {
    return month;
  }

  public long selectedDay() {
    return selectedDay;
  }

  public long monthStartDay() {
    return Math.addExact(
        Math.multiplyExact(cycle, (long) DAYS_PER_YEAR), (long) (month - 1) * DAYS_PER_MONTH);
  }

  public long monthEndDayExclusive() {
    return Math.addExact(monthStartDay(), DAYS_PER_MONTH);
  }

  /** 将任意持久化/会话字段夹紧到当前真实月份；未来月份回落到本月。 */
  public static AccountCalendarWindowV1 normalize(
      long cycle, int month, long selectedDay, long todayGameDay) {
    if (todayGameDay < 0L) {
      long safeCycle = cycle == UNINITIALIZED_DAY || cycle < 0L ? 0L : cycle;
      int safeMonth = month >= 1 && month <= MONTHS_PER_YEAR ? month : 1;
      long safeSelected =
          isValidDayInWindow(safeCycle, safeMonth, selectedDay) ? selectedDay : UNINITIALIZED_DAY;
      return new AccountCalendarWindowV1(safeCycle, safeMonth, safeSelected);
    }
    long currentCycle = todayGameDay / DAYS_PER_YEAR;
    int currentMonth = (int) ((todayGameDay % DAYS_PER_YEAR) / DAYS_PER_MONTH) + 1;
    if (cycle == UNINITIALIZED_DAY) {
      return new AccountCalendarWindowV1(currentCycle, currentMonth, todayGameDay);
    }
    long safeCycle = Math.max(0L, cycle);
    int safeMonth = month >= 1 && month <= MONTHS_PER_YEAR ? month : 1;
    if (safeCycle > currentCycle || (safeCycle == currentCycle && safeMonth > currentMonth)) {
      safeCycle = currentCycle;
      safeMonth = currentMonth;
      selectedDay = UNINITIALIZED_DAY;
    }
    long safeSelected =
        isValidDayInWindow(safeCycle, safeMonth, selectedDay) && selectedDay <= todayGameDay
            ? selectedDay
            : UNINITIALIZED_DAY;
    return new AccountCalendarWindowV1(safeCycle, safeMonth, safeSelected);
  }

  /** 在有界范围内前后切换月份；越界方向保持原窗口和选中日不变。 */
  public AccountCalendarWindowV1 shift(int delta, long todayGameDay) {
    AccountCalendarWindowV1 normalized = normalize(cycle, month, selectedDay, todayGameDay);
    if (delta == 0) {
      return normalized;
    }
    long nextCycle = normalized.cycle;
    int nextMonth = normalized.month;
    if (delta < 0) {
      if (nextMonth > 1) {
        nextMonth--;
      } else if (nextCycle > 0L) {
        nextCycle--;
        nextMonth = MONTHS_PER_YEAR;
      } else {
        // 已经位于当前游戏历最早月份时，向前切换是幂等无操作，保留原选中日。
        return normalized;
      }
    } else {
      long currentCycle = todayGameDay < 0L ? normalized.cycle : todayGameDay / DAYS_PER_YEAR;
      int currentMonth =
          todayGameDay < 0L
              ? normalized.month
              : (int) ((todayGameDay % DAYS_PER_YEAR) / DAYS_PER_MONTH) + 1;
      if (todayGameDay < 0L
          || normalized.cycle > currentCycle
          || (normalized.cycle == currentCycle && normalized.month >= currentMonth)) {
        // 不允许越过当前月份或进入未来；边界请求不破坏当前选择。
        return normalized;
      }
      if (nextMonth < MONTHS_PER_YEAR) {
        nextMonth++;
      } else {
        nextCycle++;
        nextMonth = 1;
      }
    }
    return normalize(nextCycle, nextMonth, UNINITIALIZED_DAY, todayGameDay);
  }

  /** 只接受当前显示月份内、且不晚于当前游戏日的选中日。 */
  public AccountCalendarWindowV1 select(long day, long todayGameDay) {
    AccountCalendarWindowV1 normalized = normalize(cycle, month, selectedDay, todayGameDay);
    if (day == UNINITIALIZED_DAY
        || day < 0L
        || (todayGameDay >= 0L && day > todayGameDay)
        || !isValidDayInWindow(normalized.cycle, normalized.month, day)) {
      return normalized;
    }
    return new AccountCalendarWindowV1(normalized.cycle, normalized.month, day);
  }

  /**
   * 在全历范围内点选任意一个已经发生的游戏日，并把月份窗口同步到该日所在周期。
   *
   * <p>{@link #select(long, long)} 只服务于当前月份网格的命中校验，因此不能直接承接年历中
   * 跨月或跨年的日期格。这里先由被点日期反推出真实周期与月份，再交给同一套归一化和未来日期 校验，既不生成不存在的月份，也保证月历与年历选择状态最终落在同一个合法窗口。
   */
  public AccountCalendarWindowV1 selectAcrossMonths(long day, long todayGameDay) {
    if (day == UNINITIALIZED_DAY || day < 0L || (todayGameDay >= 0L && day > todayGameDay)) {
      return normalize(cycle, month, selectedDay, todayGameDay);
    }
    long targetCycle = day / DAYS_PER_YEAR;
    int targetMonth = (int) ((day % DAYS_PER_YEAR) / DAYS_PER_MONTH) + 1;
    return normalize(targetCycle, targetMonth, UNINITIALIZED_DAY, todayGameDay)
        .select(day, todayGameDay);
  }

  public boolean canShiftPrevious() {
    return cycle > 0L || month > 1;
  }

  public boolean canShiftNext(long todayGameDay) {
    if (todayGameDay < 0L) {
      return false;
    }
    long currentCycle = todayGameDay / DAYS_PER_YEAR;
    int currentMonth = (int) ((todayGameDay % DAYS_PER_YEAR) / DAYS_PER_MONTH) + 1;
    return cycle < currentCycle || (cycle == currentCycle && month < currentMonth);
  }

  private static boolean isValidDayInWindow(long cycle, int month, long day) {
    if (day < 0L || cycle < 0L || month < 1 || month > MONTHS_PER_YEAR) {
      return false;
    }
    long start =
        Math.addExact(
            Math.multiplyExact(cycle, (long) DAYS_PER_YEAR), (long) (month - 1) * DAYS_PER_MONTH);
    return day >= start && day < start + DAYS_PER_MONTH;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof AccountCalendarWindowV1)) {
      return false;
    }
    AccountCalendarWindowV1 that = (AccountCalendarWindowV1) other;
    return cycle == that.cycle && month == that.month && selectedDay == that.selectedDay;
  }

  @Override
  public int hashCode() {
    return Objects.hash(Long.valueOf(cycle), Integer.valueOf(month), Long.valueOf(selectedDay));
  }
}
