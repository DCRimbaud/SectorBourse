/*
 * 职责：把 Starsector 战役时间戳规范化为非负游戏日和 tick 映射输入。
 * 边界：负哨兵值映射为第 0 天；本类不读取游戏对象，也不持久化时间状态。
 */
package org.sectorbourse.adapters.starsector;

import com.fs.starfarer.api.campaign.CampaignClockAPI;
import java.util.Calendar;

/**
 * 在游戏适配边界规范化 Starsector 战役时间戳。
 *
 * <p>把新战役初始化期间的负哨兵时间映射到第 0 天，并按固定 86,400,000 毫秒游戏日计算非负 day 索引。 本类只处理整数时间，不读取游戏对象，也不持久化任何状态。
 */
public final class StarsectorCampaignTime {
  /** 交易所时钟使用的固定战役日长度。 */
  public static final long MILLISECONDS_PER_GAME_DAY = 86_400_000L;

  private StarsectorCampaignTime() {}

  /** 将战役前哨值负时间戳归零，其余原样返回。 */
  public static long normalizeTimestamp(long timestamp) {
    return timestamp < 0L ? 0L : timestamp;
  }

  /**
   * 从 Starsector 日历字段返回稳定非负交易日。
   *
   * <p>游戏历法中的年份可能早于公元 1970 年，其绝对毫秒时间戳为负数，不能直接用于 gameDay。此方法按 12 个月、每月 30 日的游戏历法计算日期序号。
   *
   * @param clock 活动战役时钟
   * @return 随日历年月日单调递增的非负交易日
   */
  public static long gameDay(CampaignClockAPI clock) {
    if (clock == null) {
      return 0L;
    }
    long cycle = Math.max(0L, clock.getCycle());
    long month = Math.max(1, Math.min(12, clock.getMonth()));
    long day = Math.max(1, Math.min(30, clock.getDay()));
    return Math.addExact(Math.multiplyExact(cycle, 360L), (month - 1L) * 30L + day - 1L);
  }

  /**
   * 从活动战役时钟直接返回统一的 {@code cycle-MM-dd} 展示日期。
   *
   * <p>原版 {@code getDateString()} 会输出随月份变化的缩写和周期前缀，跨日或换语言后格式不
   * 稳定；终端顶部栏、日期详情和舷窗必须共用同一条规范化历法，避免同一时刻在不同面板显示 出无法互相核对的日期。该方法只读取时钟字段，不缓存、不修改时钟。
   */
  public static String gameDate(CampaignClockAPI clock) {
    return gameDate(gameDay(clock));
  }

  /**
   * 把内部绝对游戏日还原为玩家可读的战役日期。
   *
   * <p>Starsector 战役历法每年 12 个月、每月 30 日；内部日索引从周期 0 第 1 月第 1 日起算。
   *
   * @param gameDay 非负绝对游戏日
   * @return 稳定 {@code cycle-MM-dd} 文本
   */
  public static String gameDate(long gameDay) {
    if (gameDay < 0L) {
      throw new IllegalArgumentException("gameDay must be non-negative");
    }
    long cycle = gameDay / 360L;
    long dayOfYear = gameDay % 360L;
    long month = dayOfYear / 30L + 1L;
    long day = dayOfYear % 30L + 1L;
    return String.format(java.util.Locale.ROOT, "%d-%02d-%02d", cycle, month, day);
  }

  /**
   * 在新战役负/零哨兵时间戳阶段，用日历的时分映射当日 tick。
   *
   * <p>星历时间戳在旧历年份可能为负，因此这里始终用游戏日历时分映射，避免日期已到 14:50 而市场永远停在 tick 0。
   */
  public static int tickForCalendar(CampaignClockAPI clock, int ticksPerDay) {
    if (clock == null) {
      return 0;
    }
    if (ticksPerDay < 1 || ticksPerDay > 4096) {
      throw new IllegalArgumentException("ticksPerDay must be between 1 and 4096");
    }
    long elapsedMillis = elapsedMilliseconds(clock);
    long scaled = Math.multiplyExact(elapsedMillis, (long) ticksPerDay);
    long tick = scaled / MILLISECONDS_PER_GAME_DAY;
    return (int) Math.max(0L, Math.min((long) ticksPerDay - 1L, tick));
  }

  /** 返回当前游戏日已经过的毫秒数，使用游戏日历而非 1970 epoch 时间戳。 */
  public static long elapsedMilliseconds(CampaignClockAPI clock) {
    if (clock == null) {
      return 0L;
    }
    Calendar calendar = clock.getCal();
    if (calendar == null) {
      long hour = Math.max(0L, Math.min(23L, clock.getHour()));
      return hour * 3_600_000L;
    }
    return ((calendar.get(Calendar.HOUR_OF_DAY) * 60L + calendar.get(Calendar.MINUTE)) * 60L
            + calendar.get(Calendar.SECOND))
        * 1000L;
  }
}
