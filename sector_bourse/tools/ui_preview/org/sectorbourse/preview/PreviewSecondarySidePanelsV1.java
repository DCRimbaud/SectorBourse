/*
 * 职责：为公司行动与诊断操作右侧面板构造示意内容并绘制共享 TradingPanelViewV1。
 * 输入/输出：示意边界与固定时间输出离屏像素；不读取游戏、运行时或正式存档。
 * 不变量：运行时与预览共享分组、滚动 owner、按钮、文本测量、余量说明和语义色。
 * 边界：只提供确定性示意；真实 BMFont/CJK、IME、DPI、GL 裁剪、滚轮与点击由玩家主动实机。
 * 失败语义：非法尺寸由共享视图拒绝，调用方不得吞错生成伪通过图片。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.List;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyInspectorFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyInspectorViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingPanelViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextHighlightV1;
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
    drawPanel(graphics, bounds, diagnosticsContent(), animationTimeNanos);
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

  private static TradingFormContentV1 diagnosticsContent() {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        text(TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.MUTED, "诊断操作"));
    blocks.add(
        text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.MUTED,
            "状态详情集中在主区；这里提供迁移复核、导出和验收动作。"));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.buttonCell(
                action("preview-export-diagnostics", "导出诊断", TradingFormContentV1.ToneV1.INFO),
                1f,
                120)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.buttonCell(
                action(
                    "preview-company-migration-review", "公司身份迁移", TradingFormContentV1.ToneV1.INFO),
                1f,
                120)));
    if (Boolean.getBoolean("sxb.preview.testTools")) {
      blocks.add(
          text(TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.MUTED, "验收操作"));
      blocks.add(
          TradingFormContentV1.row(
              30,
              4,
              TradingFormContentV1.buttonCell(
                  action("preview-run-acceptance", "运行完整验收", TradingFormContentV1.ToneV1.INFO),
                  1f,
                  120)));
      blocks.add(
          text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              "不启动游戏、不修改存档。"));
    }
    return new TradingFormContentV1(blocks);
  }

  /**
   * 预览内容必须在交给 retained 表单前完成本地化。
   *
   * <p>retained Text 会先按当前字体把正文切成多行片段，再请求渲染后端的翻译；若仍传入中文整句，
   * 英文环境会逐片命中不到完整译文。这里提前生成最终显示文字，使测量、换行和截断都基于英文。
   */
  private static TradingFormContentV1.TextBlockV1 text(
      TradingFormContentV1.TextRoleV1 role, TradingFormContentV1.ToneV1 tone, String value) {
    return TradingFormContentV1.text(role, tone, PreviewCopyV1.t(value));
  }

  private static TradingFormContentV1.TextBlockV1 highlightedText(
      TradingFormContentV1.TextRoleV1 role,
      TradingFormContentV1.ToneV1 tone,
      String value,
      String highlight,
      int colorArgb) {
    return TradingFormContentV1.highlightedText(
        role,
        tone,
        PreviewCopyV1.t(value),
        new UiTextHighlightV1(PreviewCopyV1.t(highlight), colorArgb));
  }

  private static TradingFormContentV1.ActionV1 action(
      String id, String label, TradingFormContentV1.ToneV1 tone) {
    return new TradingFormContentV1.ActionV1(
        id, PreviewCopyV1.t(label), true, false, tone, PreviewSecondarySidePanelsV1::noOp);
  }

  private static void noOp() {
    return;
  }
}
