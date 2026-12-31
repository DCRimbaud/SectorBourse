/*
 * 职责：为公司行动与诊断操作右侧面板构造示意内容并绘制共享 TradingPanelViewV1。
 * 输入/输出：示意边界与固定时间输出离屏像素；不读取游戏、运行时或正式存档。
 * 不变量：运行时与预览共享分组、滚动 owner、按钮、文本测量、余量说明和语义色。
 * 边界：只提供确定性示意；真实 BMFont/CJK、IME、DPI、GL 裁剪、滚轮与点击由玩家主动实机。
 * 失败语义：非法尺寸由共享视图拒绝，调用方不得吞错生成伪通过图片。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyInspectorFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyInspectorViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.DiagnosticsFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingPanelViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** Java2D 预览的公司行动与诊断右侧面板入口。 */
final class PreviewSecondarySidePanelsV1 {
  private PreviewSecondarySidePanelsV1() {}

  static void drawCompany(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      boolean candidate,
      boolean newsSectionActive,
      long animationTimeNanos) {
    int width = Math.max(1, Math.round(bounds.width()));
    int height = Math.max(1, Math.round(bounds.height()));
    CompanyInspectorViewV1 view =
        new CompanyInspectorViewV1(
            width,
            height,
            CompanyInspectorFixtureContentV1.create(
                candidate, newsSectionActive, PreviewCopyV1::t, ignored -> {}));
    UiRoot root = new UiRoot(view);
    for (org.sectorbourse.adapters.starsector.ui.framework.UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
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

  static void drawDiagnostics(
      Graphics2D graphics, TradingWorkstationLayoutV1.Bounds bounds, long animationTimeNanos) {
    drawPanel(
        graphics,
        bounds,
        DiagnosticsFixtureContentV1.side(
            PreviewCopyV1::t, ignored -> {}, Boolean.getBoolean("sxb.preview.testTools")),
        animationTimeNanos);
  }

  private static void drawPanel(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      TradingFormContentV1 content,
      long animationTimeNanos) {
    int width = Math.max(1, Math.round(bounds.width()));
    int height = Math.max(1, Math.round(bounds.height()));
    TradingPanelViewV1 view = new TradingPanelViewV1(width, height, content, 8, 5);
    UiRoot root = new UiRoot(view);
    for (org.sectorbourse.adapters.starsector.ui.framework.UiNode target : view.focusTargets()) {
      root.registerFocusTarget(target);
    }
    Graphics2D clipped = (Graphics2D) graphics.create();
    try {
      clipped.translate(Math.round(bounds.x()), Math.round(bounds.y()));
      clipped.clipRect(0, 0, width, height);
      Java2DUiRenderContext context = new Java2DUiRenderContext(clipped, animationTimeNanos);
      root.layout(UiRect.viewport(width, height), context);
      root.paint(context);
      PreviewReadOnlyDataV1.paintPorthole(clipped, view.portholeBounds(), animationTimeNanos);
    } finally {
      clipped.dispose();
    }
  }
}
