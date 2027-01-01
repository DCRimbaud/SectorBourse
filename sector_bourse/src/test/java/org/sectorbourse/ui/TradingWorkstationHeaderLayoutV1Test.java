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
  void standardMasterMatchesWidenedReadableHeaderGeometry() {
    TradingWorkstationHeaderLayoutV1 layout =
        TradingWorkstationHeaderLayoutV1.resolve(1920f, TradingWorkstationLayoutV1.HEADER_HEIGHT);

    assertEquals(6f, layout.navigation().x(), 0.001f);
    assertEquals(299f, layout.navigation().width(), 0.001f);
    assertEquals(layout.navigation().right() + 8f, layout.ticker().x(), 0.001f);
    // 正文提升到 13px 后，行业条与资金卡从原 430/330px 扩到 520/370px；
    // 新增宽度来自原本闲置的中央空隙，不挤压左右主栏。
    assertEquals(TradingWorkstationHeaderLayoutV1.SECTOR_WIDTH, layout.ticker().width(), 0.001f);
    assertEquals(68f, layout.tradeDirector().width(), 0.001f);
    // 宽屏英文 Indices/Porthole/Close [ESC] 均在 14px 正文下完整显示；72/72/104px
    // 只在 1920 母版及更宽视口启用，紧凑最小宽度另走独立常量避免 1170 溢出。
    assertEquals(72f, layout.index().width(), 0.001f);
    assertEquals(128f, layout.time().width(), 0.001f);
    assertEquals(370f, layout.account().width(), 0.001f);
    assertEquals(72f, layout.porthole().width(), 0.001f);
    assertEquals(104f, layout.close().width(), 0.001f);
    assertEquals(1912f, layout.close().right(), 0.001f);
  }

  @Test
  void compactHeadersKeepEveryRegionOrderedAndNonOverlapping() {
    int[][] headers = {
      {1170, (int) TradingWorkstationLayoutV1.HEADER_HEIGHT},
      {1366, (int) TradingWorkstationLayoutV1.HEADER_HEIGHT},
      {1920, (int) TradingWorkstationLayoutV1.HEADER_HEIGHT},
      {2560, (int) TradingWorkstationLayoutV1.HEADER_HEIGHT}
    };
    for (int[] entry : headers) {
      float width = entry[0];
      TradingWorkstationHeaderLayoutV1 layout =
          TradingWorkstationHeaderLayoutV1.resolve(width, entry[1], true);
      assertTrue(layout.navigation().right() < layout.ticker().x());
      assertTrue(layout.ticker().right() < layout.tradeDirector().x());
      assertTrue(layout.tradeDirector().right() < layout.index().x());
      assertTrue(layout.index().right() < layout.time().x());
      assertTrue(layout.time().right() < layout.account().x());
      assertTrue(layout.account().right() < layout.porthole().x());
      assertTrue(layout.porthole().right() < layout.close().x());
      assertTrue(layout.ticker().width() >= TradingWorkstationHeaderLayoutV1.MIN_SECTOR_WIDTH);
      assertTrue(
          layout.account().width() >= TradingWorkstationHeaderLayoutV1.COMPACT_MIN_ACCOUNT_WIDTH);
      if (width >= 1366f) {
        assertTrue(
            layout.account().width() >= TradingWorkstationHeaderLayoutV1.COMPACT_ACCOUNT_WIDTH,
            "1366px 及以上应保留完整紧凑资金宽度: " + layout.account());
      }
      assertTrue(
          layout.close().right() <= width - TradingWorkstationHeaderLayoutV1.RIGHT_MARGIN + 0.001f);
    }
  }

  @Test
  void slotHitTestingCoversEveryCommandRegionAndRejectsGaps() {
    TradingWorkstationHeaderLayoutV1 layout =
        TradingWorkstationHeaderLayoutV1.resolve(1920f, TradingWorkstationLayoutV1.HEADER_HEIGHT);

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
    return TradingWorkstationHeaderLayoutV1.resolve(1920f, TradingWorkstationLayoutV1.HEADER_HEIGHT)
        .slotAt(bounds.x() + 1f, bounds.y() + 1f);
  }
}
