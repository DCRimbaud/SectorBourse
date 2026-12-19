/*
 * 职责：验证行情列表列布局在宽窄视口下保持列边界和迷你图预算。
 * 边界：只测试纯布局算术，不依赖 Starsector 字体或 UI 进程。
 */
package org.sectorbourse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MarketWatchColumnLayoutV1Test {
  @Test
  void wideRowKeepsDistinctNameAndChangeColumns() {
    MarketWatchColumnLayoutV1.Layout layout = MarketWatchColumnLayoutV1.resolve(320f, 48f);

    assertEquals(320f, layout.rowWidth(), 0.001f);
    assertEquals(48f, layout.sparklineWidth(), 0.001f);
    assertTrue(layout.nameWidth() >= 40f);
    assertTrue(layout.changeWidth() >= 56f);
    assertEquals(layout.contentWidth(), layout.changeLeft() + layout.changeWidth(), 0.001f);
  }

  @Test
  void narrowRowNeverOverflows() {
    MarketWatchColumnLayoutV1.Layout layout = MarketWatchColumnLayoutV1.resolve(92f, 48f);

    assertTrue(layout.contentWidth() > 0f);
    assertTrue(layout.nameWidth() > 0f);
    assertTrue(layout.changeWidth() > 0f);
    assertTrue(layout.changeLeft() + layout.changeWidth() <= layout.contentWidth());
  }

  @Test
  void sparklineCannotConsumeMoreThanTheRow() {
    MarketWatchColumnLayoutV1.Layout layout = MarketWatchColumnLayoutV1.resolve(40f, 200f);

    assertEquals(40f, layout.sparklineWidth(), 0.001f);
    assertTrue(layout.nameWidth() > 0f);
    assertTrue(layout.changeWidth() > 0f);
  }
}
