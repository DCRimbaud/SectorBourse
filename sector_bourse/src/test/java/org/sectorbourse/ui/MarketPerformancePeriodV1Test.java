/*
 * 职责：验证行情收益周期与回看天数的稳定映射。
 * 边界：只测试显示周期定义，不读取运行时或市场数据。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MarketPerformancePeriodV1Test {
  @Test
  void periodsExposeStableDaysAndLocalizationKeys() {
    assertEquals(7, MarketPerformancePeriodV1.WEEK.lookbackDays());
    assertEquals(30, MarketPerformancePeriodV1.MONTH.lookbackDays());
    assertEquals(90, MarketPerformancePeriodV1.QUARTER.lookbackDays());
    assertEquals(180, MarketPerformancePeriodV1.HALF_YEAR.lookbackDays());
    assertEquals(365, MarketPerformancePeriodV1.YEAR.lookbackDays());
    assertEquals("sxb.ui.market.period.quarter", MarketPerformancePeriodV1.QUARTER.labelKey());
    assertEquals(MarketPerformancePeriodV1.MONTH, MarketPerformancePeriodV1.WEEK.next());
    assertEquals(MarketPerformancePeriodV1.QUARTER, MarketPerformancePeriodV1.MONTH.next());
    assertEquals(MarketPerformancePeriodV1.HALF_YEAR, MarketPerformancePeriodV1.QUARTER.next());
    assertEquals(MarketPerformancePeriodV1.YEAR, MarketPerformancePeriodV1.HALF_YEAR.next());
    assertEquals(MarketPerformancePeriodV1.WEEK, MarketPerformancePeriodV1.YEAR.next());
  }
}
