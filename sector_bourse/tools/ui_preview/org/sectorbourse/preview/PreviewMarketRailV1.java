/*
 * 职责：为 Java2D 示意构造 MarketRailContentV1 样本并绘制共享 MarketRailViewV1 树。
 * 输入/输出：示意边界、分组/筛选模式和动画时间输出离屏像素；不读取游戏、运行时或正式存档。
 * 不变量：预览与运行时共享页签、控制按钮、双行信息、列宽、自选加减号和裁剪，不保留迷你图或直绘轨道。
 * 边界：只提供确定性示意数据；真实字体、DPI、GL 裁剪、滚动和命中选择必须由玩家主动实机确认。
 * 失败语义：非法尺寸由共享视图拒绝，调用方不得吞错生成伪通过图片。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** Java2D 预览的共享左侧自选/股票轨道入口。 */
final class PreviewMarketRailV1 {
  private PreviewMarketRailV1() {}

  static void draw(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      boolean grouped,
      boolean screener,
      long animationTimeNanos) {
    int width = Math.max(1, Math.round(bounds.width()));
    int height = Math.max(1, Math.round(bounds.height()));
    MarketRailViewV1 view =
        new MarketRailViewV1(width, height, sampleContent(width, height, grouped, screener));
    UiRoot root = new UiRoot(view);
    Graphics2D clipped = (Graphics2D) graphics.create();
    try {
      clipped.translate(Math.round(bounds.x()), Math.round(bounds.y()));
      clipped.clipRect(0, 0, width, height);
      Java2DUiRenderContext context = new Java2DUiRenderContext(clipped, animationTimeNanos);
      root.layout(UiRect.viewport(width, height), context);
      root.paint(context);
    } finally {
      clipped.dispose();
    }
  }

  static MarketRailContentV1 sampleContent(
      int width, int height, boolean grouped, boolean screener) {
    return MarketRailFixtureContentV1.create(
        height,
        grouped,
        !screener,
        screener,
        screener ? "晶格材料集团" : "科尔文材料集团",
        PreviewCopyV1::t,
        ignored -> {});
  }
}
