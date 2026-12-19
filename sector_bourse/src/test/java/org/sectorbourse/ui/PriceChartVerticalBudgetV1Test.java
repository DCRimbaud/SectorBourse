/*
 * 职责：验证小高度图表优先保留主价格区，常规高度再显示指标与活动量副图。
 * 边界：不渲染 GL、不读取市场数据。
 * 最近修改：2026-12-11。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PriceChartVerticalBudgetV1Test {
  @Test
  void compactChartKeepsPrimaryPlotBeforeActivityPanel() {
    PriceChartVerticalBudgetV1 budget = PriceChartVerticalBudgetV1.resolve(254f, true, true);

    assertTrue(budget.indicatorHeight() > 0f);
    assertEquals(0f, budget.volumeHeight());
    assertTrue(budget.primaryPlotHeight() >= 72f);
  }

  @Test
  void activityPanelFitsWhenNoIndicatorCompetes() {
    PriceChartVerticalBudgetV1 budget = PriceChartVerticalBudgetV1.resolve(254f, false, true);

    assertEquals(0f, budget.indicatorHeight());
    assertTrue(budget.volumeHeight() > 0f);
    assertTrue(budget.primaryPlotHeight() >= 72f);
  }

  @Test
  void roomyChartKeepsBothSecondaryPanelsBounded() {
    PriceChartVerticalBudgetV1 budget = PriceChartVerticalBudgetV1.resolve(500f, true, true);

    assertTrue(budget.indicatorHeight() > 0f);
    assertTrue(budget.volumeHeight() > 0f);
    assertTrue(budget.primaryPlotHeight() > budget.indicatorHeight());
    assertTrue(
        budget.topInset()
                + budget.bottomInset()
                + budget.indicatorHeight()
                + budget.volumeHeight()
                + budget.primaryPlotHeight()
            <= 500f);
  }

  @Test
  void invalidHeightIsRejected() {
    assertThrows(
        IllegalArgumentException.class, () -> PriceChartVerticalBudgetV1.resolve(0f, true, true));
  }
}
