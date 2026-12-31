/*
 * 职责：验证行情收益周期的本地化键与按钮轮转顺序。
 * 边界：只测试显示周期定义，不读取运行时或市场数据。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MarketPerformancePeriodV1Test {
  @Test
  void periodsExposeStableLocalizationKeysAndCycleOrder() {
    assertEquals("sxb.ui.market.period.quarter", MarketPerformancePeriodV1.QUARTER.labelKey());
    assertEquals(MarketPerformancePeriodV1.MONTH, MarketPerformancePeriodV1.WEEK.next());
    assertEquals(MarketPerformancePeriodV1.QUARTER, MarketPerformancePeriodV1.MONTH.next());
    assertEquals(MarketPerformancePeriodV1.HALF_YEAR, MarketPerformancePeriodV1.QUARTER.next());
    assertEquals(MarketPerformancePeriodV1.YEAR, MarketPerformancePeriodV1.HALF_YEAR.next());
    assertEquals(MarketPerformancePeriodV1.THREE_YEAR, MarketPerformancePeriodV1.YEAR.next());
    assertEquals(
        MarketPerformancePeriodV1.SINCE_START, MarketPerformancePeriodV1.THREE_YEAR.next());
    assertEquals(MarketPerformancePeriodV1.WEEK, MarketPerformancePeriodV1.SINCE_START.next());
    assertEquals(
        "sxb.ui.market.period.three_year", MarketPerformancePeriodV1.THREE_YEAR.labelKey());
    assertEquals(
        "sxb.ui.market.period.since_start", MarketPerformancePeriodV1.SINCE_START.labelKey());
  }
}
