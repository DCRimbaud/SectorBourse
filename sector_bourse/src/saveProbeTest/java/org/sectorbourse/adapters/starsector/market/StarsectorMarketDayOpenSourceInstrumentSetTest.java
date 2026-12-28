/*
 * 职责：验证下一交易日原始观察的工具集合同时保留现有标的并纳入新上市公司。
 * 边界：只测试纯集合合并，不构造报价、不读取游戏 API、不访问存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class StarsectorMarketDayOpenSourceInstrumentSetTest {
  @Test
  void mergesCurrentAndPlannedInstrumentsInStableOrder() {
    List<String> current = Arrays.asList("eq.company.v1.b", "equity:a");
    LinkedHashSet<String> planned =
        new LinkedHashSet<String>(Arrays.asList("eq.company.v1.c", "eq.company.v1.b", "equity:a"));

    assertEquals(
        Arrays.asList("eq.company.v1.b", "eq.company.v1.c", "equity:a"),
        StarsectorMarketDayOpenSource.mergeDayOpenInstrumentIds(current, planned));
  }

  @Test
  void preservesCurrentInstrumentSetWhenNoNewCompanyIsPlanned() {
    List<String> current = Collections.singletonList("equity:a");
    assertEquals(
        current,
        StarsectorMarketDayOpenSource.mergeDayOpenInstrumentIds(
            current, Collections.<String>emptySet()));
  }
}
