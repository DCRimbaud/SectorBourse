/*
 * 职责：在离线 Java2D 适配层把共享价格图表夹具安装到生产 PriceChartViewV1 并绘制 retained 画布。
 * 输入/输出：示意图表边界和动画时间输出离屏像素；不构造第二套 Content、画布、按钮或命中逻辑。
 * 边界：只做预览悬停演示与像素后端适配；真实数据、动作和字体仍由生产链路负责。
 * 失败语义：非法尺寸由共享视图拒绝，调用方不得吞掉异常生成伪通过图片。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import java.util.List;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartCanvasV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiInputEventV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.PriceChartBarGeometryV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** Java2D 预览的价格图表入口；页面结构全部来自共享生产 View 与夹具。 */
final class PreviewPriceChartV1 {
  private PreviewPriceChartV1() {}

  static void draw(
      Graphics2D graphics, TradingWorkstationLayoutV1.Bounds bounds, long animationTimeNanos) {
    int width = Math.max(1, Math.round(bounds.width()));
    int height = Math.max(1, Math.round(bounds.height()));
    PriceChartViewV1 view =
        new PriceChartViewV1(width, height, PriceChartFixtureContentV1.create(ignored -> {}));
    UiRoot root = new UiRoot(view);
    Graphics2D clipped = (Graphics2D) graphics.create();
    try {
      clipped.translate(Math.round(bounds.x()), Math.round(bounds.y()));
      clipped.clipRect(0, 0, width, height);
      Java2DUiRenderContext context = new Java2DUiRenderContext(clipped, animationTimeNanos);
      root.layout(UiRect.viewport(width, height), context);
      if (Boolean.getBoolean("sxb.preview.chartHover")) {
        PriceChartCanvasV1 canvas = view.canvas();
        if (canvas != null && canvas.plotBounds().isPositive()) {
          List<PriceChartProjectedSeriesV1.CandleV1> visible = canvas.frame().visibleCandles();
          int hoverIndex = -1;
          long hoverDay = PriceChartFixtureContentV1.defaultHoverDayId();
          for (int index = 0; index < visible.size(); index++) {
            if (visible.get(index).endDayId() == hoverDay) {
              hoverIndex = index;
              break;
            }
          }
          if (hoverIndex >= 0) {
            UiRect plot = canvas.plotBounds();
            float x =
                PriceChartBarGeometryV1.centerX(plot.x(), plot.width(), visible.size(), hoverIndex);
            root.dispatchInput(UiInputEventV1.pointerMove(x, plot.y() + plot.height() * 0.35f, 0));
          }
        }
      }
      root.paint(context);
    } finally {
      clipped.dispose();
    }
  }
}
