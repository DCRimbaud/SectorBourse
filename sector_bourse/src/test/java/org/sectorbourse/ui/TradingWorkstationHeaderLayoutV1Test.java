/*
 * 测试职责：锁定 0.10.0 命令栏的八段顺序、目标尺寸、槽间空隙和紧凑视口回退。
 * 边界：只使用纯布局输入，不读取游戏、UI 或渲染状态。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class TradingWorkstationHeaderLayoutV1Test {
  @Test
  void standardMasterMatchesZeroTenHeaderGeometry() {
    TradingWorkstationHeaderLayoutV1 layout = TradingWorkstationHeaderLayoutV1.resolve(1920f, 48f);

    assertEquals(6f, layout.navigation().x(), 0.001f);
    assertEquals(299f, layout.navigation().width(), 0.001f);
    assertEquals(layout.navigation().right() + 8f, layout.ticker().x(), 0.001f);
    assertEquals(430f, layout.ticker().width(), 0.001f);
    assertEquals(68f, layout.tradeDirector().width(), 0.001f);
    assertEquals(54f, layout.index().width(), 0.001f);
    assertEquals(128f, layout.time().width(), 0.001f);
    assertEquals(330f, layout.account().width(), 0.001f);
    assertEquals(60f, layout.porthole().width(), 0.001f);
    assertEquals(82f, layout.close().width(), 0.001f);
    assertEquals(1912f, layout.close().right(), 0.001f);
  }

  @Test
  void compactHeadersKeepEveryRegionOrderedAndNonOverlapping() {
    int[][] headers = {{1170, 48}, {1366, 48}, {1920, 48}, {2560, 48}};
    for (int[] entry : headers) {
      float width = entry[0];
      TradingWorkstationHeaderLayoutV1 layout =
          TradingWorkstationHeaderLayoutV1.resolve(width, 48f, true);
      assertTrue(layout.navigation().right() < layout.ticker().x());
      assertTrue(layout.ticker().right() < layout.tradeDirector().x());
      assertTrue(layout.tradeDirector().right() < layout.index().x());
      assertTrue(layout.index().right() < layout.time().x());
      assertTrue(layout.time().right() < layout.account().x());
      assertTrue(layout.account().right() < layout.porthole().x());
      assertTrue(layout.porthole().right() < layout.close().x());
      assertTrue(layout.ticker().width() >= TradingWorkstationHeaderLayoutV1.MIN_SECTOR_WIDTH);
      assertTrue(
          layout.account().width() >= TradingWorkstationHeaderLayoutV1.COMPACT_ACCOUNT_WIDTH);
      assertTrue(
          layout.close().right() <= width - TradingWorkstationHeaderLayoutV1.RIGHT_MARGIN + 0.001f);
    }
  }

  @Test
  void slotHitTestingCoversEveryCommandRegionAndRejectsGaps() {
    TradingWorkstationHeaderLayoutV1 layout = TradingWorkstationHeaderLayoutV1.resolve(1920f, 48f);

    assertEquals(TradingWorkstationHeaderLayoutV1.SlotV1.NAVIGATION, slot(layout.navigation()));
    assertEquals(TradingWorkstationHeaderLayoutV1.SlotV1.TICKER, slot(layout.ticker()));
    assertEquals(
        TradingWorkstationHeaderLayoutV1.SlotV1.TRADE_DIRECTOR, slot(layout.tradeDirector()));
    assertEquals(TradingWorkstationHeaderLayoutV1.SlotV1.INDEX, slot(layout.index()));
    assertEquals(TradingWorkstationHeaderLayoutV1.SlotV1.TIME, slot(layout.time()));
    assertEquals(TradingWorkstationHeaderLayoutV1.SlotV1.ACCOUNT, slot(layout.account()));
    assertEquals(TradingWorkstationHeaderLayoutV1.SlotV1.PORTHOLE, slot(layout.porthole()));
    assertEquals(TradingWorkstationHeaderLayoutV1.SlotV1.CLOSE, slot(layout.close()));
    assertEquals(
        TradingWorkstationHeaderLayoutV1.SlotV1.NONE,
        layout.slotAt(layout.navigation().right() + 2f, layout.navigation().y() + 2f));
    assertEquals(9, TradingWorkstationHeaderLayoutV1.SlotV1.values().length);
  }

  @Test
  void rejectsHeaderWithoutReadableRegionWidthOrPositiveHeight() {
    assertThrows(
        IllegalArgumentException.class, () -> TradingWorkstationHeaderLayoutV1.resolve(500f, 44f));
    assertThrows(
        IllegalArgumentException.class, () -> TradingWorkstationHeaderLayoutV1.resolve(1366f, 4f));
  }

  private static TradingWorkstationHeaderLayoutV1.SlotV1 slot(
      TradingWorkstationLayoutV1.Bounds bounds) {
    return TradingWorkstationHeaderLayoutV1.resolve(1920f, 48f)
        .slotAt(bounds.x() + 1f, bounds.y() + 1f);
  }
}
