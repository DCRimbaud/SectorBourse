/*
 * 职责：把共享 ContextHeaderContentV1 夹具安装到生产 ContextHeaderViewV1 并输出 Java2D 示意像素。
 * 数据流：工作区/历史状态选择共享夹具分支，PreviewCopyV1 只负责展示翻译，视图与布局完全复用生产实现。
 * 不变量：不在预览侧重建标题、主值、说明、高亮或动作树；每个工作区只保留内容夹具的一处声明。
 * 边界：只做离线像素后端适配；真实 Campaign 数据、GL 裁剪、DPI 与点击仍由运行时负责。
 * 失败语义：非法尺寸由共享视图拒绝，翻译缺失由 PreviewCopyV1 报告并使加载失败。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** Java2D 预览的共享顶部上下文信息条入口。 */
final class PreviewContextHeaderV1 {
  private PreviewContextHeaderV1() {}

  static void draw(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      ContextHeaderContentV1 content,
      long animationTimeNanos) {
    int width = Math.max(1, Math.round(bounds.width()));
    int height = Math.max(1, Math.round(bounds.height()));
    ContextHeaderViewV1 view = new ContextHeaderViewV1(width, height, content);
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

  static ContextHeaderContentV1 contentFor(String workspace, boolean orderHistory) {
    switch (workspace == null ? "" : workspace) {
      case "MARKETS":
        return ContextHeaderFixtureContentV1.markets(PreviewCopyV1::t);
      case "ORDERS":
        return ContextHeaderFixtureContentV1.orders(orderHistory, PreviewCopyV1::t);
      case "ACCOUNT":
        return ContextHeaderFixtureContentV1.account(PreviewCopyV1::t);
      case "PORTHOLE":
        return ContextHeaderFixtureContentV1.porthole(PreviewCopyV1::t);
      case "COMPANY":
        return ContextHeaderFixtureContentV1.company(false, PreviewCopyV1::t, ignored -> {});
      case "COMPANY_CANDIDATE":
        return ContextHeaderFixtureContentV1.company(true, PreviewCopyV1::t, ignored -> {});
      case "DIAGNOSTICS":
        return ContextHeaderFixtureContentV1.diagnostics(PreviewCopyV1::t);
      case "TRADING":
      case "INPUT":
      default:
        return ContextHeaderFixtureContentV1.trading(PreviewCopyV1::t, ignored -> {});
    }
  }
}
