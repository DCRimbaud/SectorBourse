/*
 * 职责：使用运行时同一 retained Modal 树绘制公司目录迁移预览、阻断和失败状态。
 * 输入/输出：Java2D Graphics2D、固定工作台布局、示意状态和动画时间输出像素。
 * 不变量：只通过 TradingOverlayPanelV1、TradingFormContentV1 和 UiRoot 层栈布局绘制。
 * 边界：只用于 LAYOUT SCHEMATIC；不读取存档、目录或运行时，也不证明真实字体/点击。
 * 失败语义：非法尺寸由共享视图拒绝，不吞异常生成伪通过图片。
 * 最近修改：2026-12-16。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.List;
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingModalScrimV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingOverlayPanelV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerKindV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextHighlightV1;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** 公司目录人工迁移 Modal 的 Java2D retained 示意。 */
final class PreviewCompanyCatalogMigrationV1 {
  enum State {
    READY,
    BLOCKED,
    FAILED
  }

  private PreviewCompanyCatalogMigrationV1() {}

  static void draw(
      Graphics2D graphics,
      TradingWorkstationLayoutV1 layout,
      State state,
      long animationTimeNanos) {
    float shellWidth = layout.header().width();
    float shellHeight = layout.windowHeight();
    int panelWidth = TradingOverlayPanelV1.modalWidthFor(shellWidth);
    int panelHeight = TradingOverlayPanelV1.compactModalHeightFor(shellHeight);
    TradingOverlayPanelV1 overlay =
        new TradingOverlayPanelV1(panelWidth, panelHeight, content(state), 10, 6);
    UiRoot root = new UiRoot(new TradingModalScrimV1());
    Graphics2D modalGraphics = (Graphics2D) graphics.create();
    try {
      modalGraphics.clipRect(0, 0, Math.round(shellWidth), Math.round(shellHeight));
      Java2DUiRenderContext context = new Java2DUiRenderContext(modalGraphics, animationTimeNanos);
      UiRect viewport = UiRect.viewport(shellWidth, shellHeight);
      root.layout(viewport, context);
      root.openLayer(
          UiLayerKindV1.MODAL,
          overlay,
          UiRect.hostBounds(
              (shellWidth - panelWidth) * 0.5f,
              (shellHeight - panelHeight) * 0.5f,
              panelWidth,
              panelHeight),
          null);
      for (UiNode target : overlay.focusTargets()) {
        root.registerFocusTarget(target);
      }
      if (!overlay.focusTargets().isEmpty()) {
        root.requestFocus(overlay.focusTargets().get(0));
      }
      root.layout(viewport, context);
      root.paint(context);
    } finally {
      modalGraphics.dispose();
    }
  }

  private static TradingFormContentV1 content(State state) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.TITLE, TradingFormContentV1.ToneV1.ACCENT, "公司身份迁移"));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            "核对后才会写入新存档代次；现金、持仓、订单和历史目标身份按同一映射保留。"));
    if (state == State.READY) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.ACCENT,
              "可确认迁移"));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.TEXT,
              "旧公司身份可映射到可移植目录身份；确认前交易与保存保持不可用。"));
      addCounts(blocks, 0);
      addTargets(blocks);
      blocks.add(
          TradingFormContentV1.row(
              30,
              4,
              button(
                  "preview-company-migration-confirm",
                  "确认迁移",
                  true,
                  true,
                  TradingFormContentV1.ToneV1.ACCENT),
              button(
                  "preview-company-migration-cancel",
                  "稍后处理",
                  true,
                  false,
                  TradingFormContentV1.ToneV1.TEXT)));
    } else if (state == State.BLOCKED) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.WARNING,
              "公司目录缺少条目"));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.WARNING,
              "未执行迁移。请启用所需 Mod 或恢复公司目录后重新检查。"));
      addCounts(blocks, 3);
      addTargets(blocks);
      blocks.add(
          TradingFormContentV1.row(
              30,
              4,
              button(
                  "preview-company-migration-confirm",
                  "确认迁移",
                  false,
                  false,
                  TradingFormContentV1.ToneV1.TEXT),
              button(
                  "preview-company-migration-refresh",
                  "重新检查",
                  true,
                  false,
                  TradingFormContentV1.ToneV1.INFO),
              button(
                  "preview-company-migration-close",
                  "关闭",
                  true,
                  false,
                  TradingFormContentV1.ToneV1.TEXT)));
    } else {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.WARNING,
              "迁移未确认"));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.WARNING,
              "保存契约未确认，本次迁移未发布；旧代次保持不变。请重新检查或读档后重试。"));
      blocks.add(
          TradingFormContentV1.row(
              30,
              4,
              button(
                  "preview-company-migration-refresh",
                  "重新检查",
                  true,
                  false,
                  TradingFormContentV1.ToneV1.INFO),
              button(
                  "preview-company-migration-close",
                  "关闭",
                  true,
                  false,
                  TradingFormContentV1.ToneV1.TEXT)));
    }
    return new TradingFormContentV1(blocks);
  }

  private static void addCounts(List<TradingFormContentV1.BlockV1> blocks, int missing) {
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            "待迁移公司 12    已可移植 228    独立市场不变 4    缺少目录条目 " + missing));
  }

  private static void addTargets(List<TradingFormContentV1.BlockV1> blocks) {
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.MUTED, "目标公司"));
    // 先按当前预览语言拼出整段和命中词，再交给高亮视图拆分，避免中文字符串被拆成无法翻译的碎片。
    boolean english = PreviewCopyV1.english();
    String corvin = PreviewCopyV1.t("科尔文材料集团");
    String aurelian = PreviewCopyV1.t("奥雷利安工业集团");
    String halden = PreviewCopyV1.t("哈尔登民生集团");
    String targetText =
        english
            ? corvin + " (CMG) · " + aurelian + " (AIG) · " + halden + " (HPG) · +9 more"
            : "科尔文材料集团 (CMG) · 奥雷利安工业集团 (AIG) · 哈尔登民生集团 (HPG) · 另有 9";
    blocks.add(
        TradingFormContentV1.highlightedText(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.TEXT,
            targetText,
            new UiTextHighlightV1(corvin, PlayerFactionColorPresetV1.PURPLE.displayArgb()),
            new UiTextHighlightV1(aurelian, PlayerFactionColorPresetV1.CYAN.displayArgb()),
            new UiTextHighlightV1(halden, PlayerFactionColorPresetV1.BLUE.displayArgb())));
  }

  private static TradingFormContentV1.CellV1 button(
      String id,
      String label,
      boolean enabled,
      boolean selected,
      TradingFormContentV1.ToneV1 tone) {
    return TradingFormContentV1.buttonCell(
        new TradingFormContentV1.ActionV1(id, label, enabled, selected, tone, () -> {}), 1f, 120);
  }
}
