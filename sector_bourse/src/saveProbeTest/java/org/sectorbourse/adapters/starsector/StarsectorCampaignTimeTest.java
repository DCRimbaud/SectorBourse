/*
 * 测试职责：验证负绝对时间戳下仍能从游戏历法得到递增交易日和日内 tick。
 * 边界：使用动态 CampaignClockAPI 形状，不读取游戏进程或存档。
 */
package org.sectorbourse.adapters.starsector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fs.starfarer.api.campaign.CampaignClockAPI;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;

class StarsectorCampaignTimeTest {
  @Test
  void calendarFieldsAdvanceDaysWhenEpochTimestampIsNegative() {
    CampaignClockAPI first = clock(206, 3, 10, 12);
    CampaignClockAPI next = clock(206, 3, 11, 0);

    assertEquals(74_229L, StarsectorCampaignTime.gameDay(first));
    assertEquals(74_230L, StarsectorCampaignTime.gameDay(next));
    assertEquals("206-03-10", StarsectorCampaignTime.gameDate(74_229L));
    assertEquals("206-03-10", StarsectorCampaignTime.gameDate(first));
    assertEquals("206-03-11", StarsectorCampaignTime.gameDate(next));
    assertEquals("207-01-01", StarsectorCampaignTime.gameDate(clock(207, 1, 1, 0)));
    assertEquals("206-01-01", StarsectorCampaignTime.gameDate(74_160L));
    assertEquals("206-03-14", StarsectorCampaignTime.gameDate(74_233L));
    assertEquals(30, StarsectorCampaignTime.tickForCalendar(first, 60));
    assertEquals(0, StarsectorCampaignTime.tickForCalendar(next, 60));
  }

  private static CampaignClockAPI clock(int cycle, int month, int day, int hour) {
    return (CampaignClockAPI)
        Proxy.newProxyInstance(
            CampaignClockAPI.class.getClassLoader(),
            new Class<?>[] {CampaignClockAPI.class},
            (proxy, method, args) -> {
              switch (method.getName()) {
                case "getCycle":
                  return cycle;
                case "getMonth":
                  return month;
                case "getDay":
                  return day;
                case "getHour":
                  return hour;
                case "getCal":
                  return null;
                case "toString":
                  return "CampaignClockShape";
                case "hashCode":
                  return System.identityHashCode(proxy);
                case "equals":
                  return proxy == args[0];
                default:
                  throw new UnsupportedOperationException(method.getName());
              }
            });
  }
}
