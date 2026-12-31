/*
 * 职责：用生产 PortholeDeckViewV1 渲染观景台预览，并把测出的透明开口交给统一环境适配器。
 * 数据流：共享 PortholeDeckFixtureContentV1 → 生产 retained 页面树 → portholeBounds() → 唯一舷窗环境绘制。
 * 不变量：右侧控制卡、状态条、玻璃设置和命中目标全部来自生产视图；本类不包含第二套窗框或玻璃算法。
 * 边界：不读取游戏、存档或真实星图；模拟星空只替代离线不可访问的 Campaign 背景，不冒充实机截图。
 * 失败语义：非法尺寸或内容由生产视图拒绝，预览不吞异常生成伪通过图。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import org.sectorbourse.adapters.starsector.ui.framework.PortholeDeckContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.PortholeDeckFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.PortholeDeckViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** 观景台页面的离线预览入口；页面组件全部由生产 retained 树负责。 */
final class PreviewPortholeDeckV1 {
  private PreviewPortholeDeckV1() {}

  static void draw(
      Graphics2D graphics, TradingWorkstationLayoutV1.Bounds bounds, long animationTimeNanos) {
    int width = Math.max(1, Math.round(bounds.width()));
    int height = Math.max(1, Math.round(bounds.height()));
    PortholeDeckContentV1 content =
        PortholeDeckFixtureContentV1.create(PreviewCopyV1::t, ignored -> {});
    PortholeDeckViewV1 view = new PortholeDeckViewV1(width, height, content);
    UiRoot root = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    Graphics2D clipped = (Graphics2D) graphics.create();
    try {
      clipped.translate(Math.round(bounds.x()), Math.round(bounds.y()));
      clipped.clipRect(0, 0, width, height);
      Java2DUiRenderContext context = new Java2DUiRenderContext(clipped, animationTimeNanos);
      root.layout(UiRect.viewport(width, height), context);
      root.paint(context);
      UiRect opening = view.portholeBounds();
      if (opening.isPositive()) {
        // 观景台是全屏模拟星图场景；其他页面则使用 paintPassThrough 保持开口真正透明。
        PreviewPortholeEnvironmentV1.paintDeck(
            clipped, opening, animationTimeNanos, content.visualSettings());
      }
    } finally {
      clipped.dispose();
    }
  }
}
