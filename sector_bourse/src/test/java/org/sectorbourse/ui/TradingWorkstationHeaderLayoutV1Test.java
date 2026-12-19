/*
 * 职责：验证单行命令栏的四段槽位、紧凑宽度、命中区和最小可读账户宽度。
 * 边界：只使用纯布局输入，不读取游戏、UI 或渲染状态。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 命令栏四段布局的像素无关契约测试。 */
class TradingWorkstationHeaderLayoutV1Test {
  @Test
  void compactCommandBarPlacesNavigationThenClockAccountAndCloseWithoutOverlap() {
    int[][] headers = {{1170, 48}, {1312, 48}, {1366, 48}, {1920, 48}, {2560, 48}};
    for (int[] entry : headers) {
      float width = entry[0];
      float height = entry[1];
      TradingWorkstationHeaderLayoutV1 layout =
          TradingWorkstationHeaderLayoutV1.resolve(width, height);
      assertEquals(TradingWorkstationHeaderLayoutV1.TIME_WIDTH, layout.time().width());
      assertEquals(TradingWorkstationHeaderLayoutV1.CLOSE_WIDTH, layout.close().width());
      assertTrue(
          layout.navigation().width() >= TradingWorkstationHeaderLayoutV1.NAVIGATION_MIN_WIDTH);
      assertTrue(
          layout.navigation().width() <= TradingWorkstationHeaderLayoutV1.NAVIGATION_MAX_WIDTH);
      assertTrue(layout.account().width() >= TradingWorkstationHeaderLayoutV1.MIN_ACCOUNT_WIDTH);
      assertTrue(layout.navigation().right() < layout.time().x());
      assertTrue(layout.time().right() < layout.account().x());
      assertTrue(layout.account().right() < layout.close().x());
      assertTrue(layout.close().right() < width);
      assertTrue(layout.navigation().x() >= TradingWorkstationHeaderLayoutV1.OUTER_INSET - 0.001f);
      assertTrue(
          layout.close().right() <= width - TradingWorkstationHeaderLayoutV1.OUTER_INSET + 0.001f);
      assertTrue(layout.navigation().y() >= 0f);
      assertTrue(layout.navigation().bottom() <= height);
    }
  }

  @Test
  void slotHitTestingExcludesGapsAndKeepsBrandAbsent() {
    TradingWorkstationHeaderLayoutV1 layout = TradingWorkstationHeaderLayoutV1.resolve(1366f, 48f);

    assertEquals(
        TradingWorkstationHeaderLayoutV1.SlotV1.NAVIGATION,
        layout.slotAt(layout.navigation().x() + 1f, layout.navigation().y() + 1f));
    assertEquals(
        TradingWorkstationHeaderLayoutV1.SlotV1.NONE,
        layout.slotAt(layout.navigation().right() + 2f, layout.navigation().y() + 1f));
    assertEquals(
        TradingWorkstationHeaderLayoutV1.SlotV1.ACCOUNT,
        layout.slotAt(layout.account().x() + 1f, layout.account().y() + 1f));
    assertEquals(
        TradingWorkstationHeaderLayoutV1.SlotV1.CLOSE,
        layout.slotAt(layout.close().x() + 1f, layout.close().y() + 1f));
    assertEquals(4, TradingWorkstationHeaderLayoutV1.SlotV1.values().length - 1);
  }

  @Test
  void rejectsHeaderWithoutReadableAccountWidthOrPositiveHeight() {
    assertThrows(
        IllegalArgumentException.class, () -> TradingWorkstationHeaderLayoutV1.resolve(500f, 44f));
    assertThrows(
        IllegalArgumentException.class, () -> TradingWorkstationHeaderLayoutV1.resolve(1366f, 4f));
  }
}
