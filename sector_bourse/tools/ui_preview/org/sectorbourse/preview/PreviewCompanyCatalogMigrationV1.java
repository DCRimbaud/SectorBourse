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
import org.sectorbourse.adapters.starsector.ui.framework.CompanyMigrationFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingModalScrimV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingOverlayPanelV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerKindV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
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
    // 三种迁移状态统一来自生产框架夹具，预览只负责把动作路由改成无副作用的离线出口。
    // 这样视觉文案、禁用态、按钮顺序和动作 ID 不会与证据场景各自维护一份而漂移。
    TradingFormContentV1 content =
        CompanyMigrationFixtureContentV1.content(
            migrationState(state), PreviewCopyV1::t, ignoredActionId -> {});
    TradingOverlayPanelV1 overlay =
        new TradingOverlayPanelV1(panelWidth, panelHeight, content, 10, 6);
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

  private static CompanyMigrationFixtureContentV1.StateV1 migrationState(State state) {
    switch (state) {
      case BLOCKED:
        return CompanyMigrationFixtureContentV1.StateV1.BLOCKED;
      case FAILED:
        return CompanyMigrationFixtureContentV1.StateV1.FAILED;
      case READY:
      default:
        return CompanyMigrationFixtureContentV1.StateV1.READY;
    }
  }
}
