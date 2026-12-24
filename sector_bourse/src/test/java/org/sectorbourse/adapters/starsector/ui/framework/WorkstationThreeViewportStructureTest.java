/*
 * 测试职责：在 1366×768、1920×1080、2560×1440 上锁定生产 layout、文本边界与真实 retained 命中。
 * 边界：使用主线程 retained 框架与共享 View 模型，不证明真实 GL、DPI、字体文件或游戏点击。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

class WorkstationThreeViewportStructureTest {
  private static final int[][] VIEWPORTS = {
    {1366, 768},
    {1920, 1080},
    {2560, 1440},
  };

  @Test
  void allTargetViewportsUseDirectProductionLayoutWithoutPaneOverlap() {
    for (int[] viewport : VIEWPORTS) {
      TradingWorkstationLayoutV1 layout =
          TradingWorkstationLayoutV1.resolve(viewport[0], viewport[1], false, true, true, true);
      List<TradingWorkstationLayoutV1.Bounds> panes =
          Arrays.asList(
              layout.header(),
              layout.marketWatch(),
              layout.quote(),
              layout.chart(),
              layout.ticket());

      assertWithin(viewport, layout.header());
      assertWithin(viewport, layout.marketWatch());
      assertWithin(viewport, layout.quote());
      assertWithin(viewport, layout.chart());
      assertWithin(viewport, layout.ticket());
      for (int left = 0; left < panes.size(); left++) {
        for (int right = left + 1; right < panes.size(); right++) {
          UiRect overlap =
              UiRect.hostBounds(
                      panes.get(left).x(),
                      panes.get(left).y(),
                      panes.get(left).width(),
                      panes.get(left).height())
                  .intersection(
                      UiRect.hostBounds(
                          panes.get(right).x(),
                          panes.get(right).y(),
                          panes.get(right).width(),
                          panes.get(right).height()));
          assertFalse(
              overlap.width() > 0.5f && overlap.height() > 0.5f,
              "panes overlap at " + viewport[0] + "x" + viewport[1]);
        }
      }
    }
  }

  @Test
  void sharedTextAndButtonRemainInsidePaneAndHitAtAllViewports() {
    UiTextStyle textStyle = UiTextStyle.singleLine("body", 18).ellipsize(false);
    for (int[] viewport : VIEWPORTS) {
      TradingWorkstationLayoutV1 layout =
          TradingWorkstationLayoutV1.resolve(viewport[0], viewport[1], false, true, true, true);
      int width = Math.max(120, Math.round(layout.quote().width()) - 16);
      Text text =
          new Text(
              UiStyle.fixed(width, 36),
              "Sector Bourse 可交易公司 1367.70 +2.10%",
              textStyle,
              UiTheme.defaults().colors().text(),
              1f);
      Button button =
          new Button(
              UiStyle.fixed(96, 28),
              "提交",
              textStyle,
              UiTheme.defaults().colors().text(),
              ignored -> true);
      Grid grid =
          new Grid(
              UiStyle.of().fillWidth(true).fillHeight(true),
              Arrays.asList(GridTrack.fixed(width), GridTrack.fixed(96)),
              Arrays.asList(GridTrack.fixed(40), GridTrack.fixed(32)),
              text,
              new Space(),
              new Space(),
              button);
      UiRoot root = new UiRoot(grid);
      root.layout(UiRect.viewport(width + 110, 80), UiTextMeasureContext.FALLBACK);

      assertTrue(text.bounds().isPositive());
      assertFalse(text.textLayout().truncated());
      assertTrue(text.textLayout().width() <= text.bounds().width() + 0.75f);
      float centerX = (button.bounds().x() + button.bounds().right()) * 0.5f;
      float centerY = (button.bounds().y() + button.bounds().bottom()) * 0.5f;
      assertNotNull(root.hitTest(centerX, centerY));
      assertTrue(root.hitTest(centerX, centerY) == button);
    }
  }

  private static void assertWithin(int[] viewport, TradingWorkstationLayoutV1.Bounds bounds) {
    assertEquals(true, bounds.width() > 0f && bounds.height() > 0f);
    assertTrue(bounds.x() >= 0f && bounds.y() >= 0f);
    assertTrue(bounds.x() + bounds.width() <= viewport[0] + 0.01f);
    assertTrue(bounds.y() + bounds.height() <= viewport[1] + 0.01f);
  }
}
