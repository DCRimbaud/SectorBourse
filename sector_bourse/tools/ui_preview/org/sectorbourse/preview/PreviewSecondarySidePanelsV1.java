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
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingPanelViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextHighlightV1;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** Java2D 预览的公司行动与诊断右侧面板入口。 */
final class PreviewSecondarySidePanelsV1 {
  private PreviewSecondarySidePanelsV1() {}

  static void drawCompany(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds bounds,
      boolean candidate,
      long animationTimeNanos) {
    drawPanel(graphics, bounds, companyContent(candidate), animationTimeNanos);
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

  private static TradingFormContentV1 companyContent(boolean candidate) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        text(TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.MUTED, "公司行动"));
    if (candidate) {
      blocks.add(
          text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.INFO,
              "上市状态 " + PreviewCatalogSampleV1.CANDIDATE_CATALOG_STATUS));
      blocks.add(
          text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.MUTED,
              "该公司是目录候选，当前存档没有对应上市标的，因此不能交易。"));
      return new TradingFormContentV1(blocks);
    }
    blocks.add(
        text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.INFO,
            "所属势力 "
                + PreviewCatalogSampleV1.DEFAULT_FACTION
                + "   行业 "
                + PreviewCatalogSampleV1.DEFAULT_SECTOR));
    blocks.add(
        text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.TEXT,
            "上市状态 正常   已上市   覆盖市场 6"));
    blocks.add(
        text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.TEXT,
            "当前市值 " + PreviewCatalogSampleV1.DEFAULT_ASSET_SIZE + "   公司资产（估算） 8.21B cr"));
    blocks.add(
        text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.INFO,
            "经营快报 偏多 +171.00M cr   估值空间 偏多 +10.2%"));
    blocks.add(
        text(TradingFormContentV1.TextRoleV1.CAPTION, TradingFormContentV1.ToneV1.MUTED, "数据限制 无"));
    blocks.add(
        text(TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.INFO, "分红公告"));
    blocks.add(
        highlightedText(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            "科尔文材料集团  已公告  公告日 206-02-20  记录日 206-03-02  支付日 206-03-12  每股 0.2400 cr",
            "科尔文材料集团",
            PlayerFactionColorPresetV1.PURPLE.argb()));
    blocks.add(
        highlightedText(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            "哈尔登民生集团  已公告  公告日 206-02-14  记录日 206-02-24  支付日 206-03-06  每股 0.1800 cr",
            "哈尔登民生集团",
            PlayerFactionColorPresetV1.BLUE.argb()));
    blocks.add(
        text(TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.INFO, "权益记录"));
    blocks.add(
        highlightedText(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.POSITIVE,
            "科尔文材料集团  应收  数量 100  24.0000 cr  记录日 206-03-02",
            "科尔文材料集团",
            PlayerFactionColorPresetV1.PURPLE.argb()));
    blocks.add(
        text(TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.INFO, "当前支付"));
    blocks.add(
        highlightedText(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.TEXT,
            "科尔文材料集团  应收  剩余 24.0000 cr  可支付。",
            "科尔文材料集团",
            PlayerFactionColorPresetV1.PURPLE.argb()));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.buttonCell(
                action(
                    "preview-dividend-pay",
                    "支付 科尔文材料集团 24.0000 cr",
                    TradingFormContentV1.ToneV1.INFO),
                1f,
                132)));
    return new TradingFormContentV1(blocks);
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
