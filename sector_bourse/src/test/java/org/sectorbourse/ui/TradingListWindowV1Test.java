/*
 * 职责：验证行情和页面表格的高度预算、页数计算和越界页夹取。
 * 边界：不启动 Starsector，也不依赖具体市场或订单实现。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class TradingListWindowV1Test {
  @Test
  void eightyTwoMarketsSplitIntoExpectedPagesWithoutDroppingRows() {
    List<Integer> markets = new ArrayList<Integer>();
    for (int index = 0; index < 82; index++) {
      markets.add(index);
    }

    assertEquals(14, TradingListWindowV1.pageCount(markets.size(), 6));
    assertEquals(Arrays.asList(0, 1, 2, 3, 4, 5), TradingListWindowV1.page(markets, 0, 6));
    assertEquals(Arrays.asList(78, 79, 80, 81), TradingListWindowV1.page(markets, 13, 6));
    assertEquals(Arrays.asList(78, 79, 80, 81), TradingListWindowV1.page(markets, 99, 6));
  }

  @Test
  void rowCapacityReservesHeadersAndNeverExceedsMaximum() {
    assertEquals(10, TradingListWindowV1.rowCapacity(280f, 80f, 20f, 12));
    assertEquals(7, TradingListWindowV1.rowCapacity(280f, 80f, 20f, 7));
    assertEquals(0, TradingListWindowV1.rowCapacity(70f, 80f, 20f, 7));
  }

  @Test
  void pageCopyIsReadOnlyAndEmptyListStillHasOnePage() {
    List<Integer> page = TradingListWindowV1.page(Arrays.asList(1, 2, 3), 0, 2);

    assertEquals(Arrays.asList(1, 2), page);
    assertThrows(UnsupportedOperationException.class, () -> page.add(9));
    assertEquals(1, TradingListWindowV1.pageCount(0, 6));
    assertTrue(TradingListWindowV1.page(new ArrayList<Integer>(), 0, 6).isEmpty());
  }

  @Test
  void windowClampsFirstRowAndKeepsRequestedVisibleBudget() {
    List<Integer> values = new ArrayList<Integer>();
    for (int index = 0; index < 10; index++) {
      values.add(index);
    }

    assertEquals(Arrays.asList(2, 3, 4), TradingListWindowV1.window(values, 2, 3));
    assertEquals(Arrays.asList(7, 8, 9), TradingListWindowV1.window(values, 99, 3));
    assertTrue(TradingListWindowV1.window(new ArrayList<Integer>(), 0, 3).isEmpty());
    assertThrows(
        IllegalArgumentException.class, () -> TradingListWindowV1.window(values, -1, 3));
  }

  @Test
  void latestFirstReturnsNewestBoundedRowsInReverseOrder() {
    List<Integer> latest = TradingListWindowV1.latestFirst(Arrays.asList(1, 2, 3, 4, 5), 3);

    assertEquals(Arrays.asList(5, 4, 3), latest);
    assertThrows(UnsupportedOperationException.class, () -> latest.add(9));
    assertTrue(TradingListWindowV1.latestFirst(Arrays.asList(1, 2), 0).isEmpty());
  }

  @Test
  void invalidWindowParametersAreRejected() {
    assertThrows(
        IllegalArgumentException.class, () -> TradingListWindowV1.rowCapacity(100f, 0f, 0f, 5));
    assertThrows(IllegalArgumentException.class, () -> TradingListWindowV1.pageCount(2, 0));
    assertThrows(
        IllegalArgumentException.class, () -> TradingListWindowV1.page(Arrays.asList(1), -1, 1));
  }
}
