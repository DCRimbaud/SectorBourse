/*
 * 职责：为 Java2D 离线预览实例化共享票据、退出计划、数值输入与账户检查器 retained 视图。
 * 数据流：PreviewCopyV1 提供英文显示文案，TradingFormFixtureContentV1 构造唯一 Content，生产 View 输出像素。
 * 不变量：预览只替换翻译函数和空动作出口，不复制表单布局、按钮、输入或模态命中树。
 * 边界：只用于 LAYOUT SCHEMATIC 预检，不证明真实字体、GL、IME 或运行时持久化。
 * 失败语义：共享视图拒绝非法尺寸时直接抛出，不能吞错生成伪通过图片。
 * 最近修改：2027-01-01。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import java.util.List;
import org.sectorbourse.adapters.starsector.ui.framework.AccountCalendarInspectorViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountInspectorViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.NumericInputModalV1;
import org.sectorbourse.adapters.starsector.ui.framework.RetainedPageViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormFixtureContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingModalScrimV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingOverlayPanelV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingPanelViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingTicketViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerKindV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** 预览端的保留交易输入与仓位面板入口。 */
final class PreviewTradingControlsV1 {
  private static final java.util.function.Consumer<String> NO_ACTION = ignored -> noOp();

  private PreviewTradingControlsV1() {}

  static void drawExitPlanModal(
      Graphics2D graphics, TradingWorkstationLayoutV1 layout, long animationTimeNanos) {
    float shellWidth = layout.header().width();
    float shellHeight = layout.windowHeight();
    int panelWidth = TradingOverlayPanelV1.exitPlanWidthFor(shellWidth);
    int panelHeight = TradingOverlayPanelV1.exitPlanHeightFor(shellHeight);
    drawOverlayPanel(
        graphics,
        shellWidth,
        shellHeight,
        panelWidth,
        panelHeight,
        UiLayerKindV1.MODAL,
        new TradingModalScrimV1(),
        TradingFormFixtureContentV1.exitPlan(false, PreviewCopyV1::t, NO_ACTION),
        animationTimeNanos);
  }

  static void drawTicket(
      Graphics2D graphics, TradingWorkstationLayoutV1.Bounds ticket, long animationTimeNanos) {
    int width = Math.max(1, Math.round(ticket.width()));
    int height = Math.max(1, Math.round(ticket.height()));
    TradingTicketViewV1 view =
        new TradingTicketViewV1(
            width,
            height,
            TradingFormFixtureContentV1.ticket(
                width,
                height,
                Boolean.getBoolean("sxb.preview.marginTicket"),
                PreviewCopyV1::t,
                NO_ACTION));
    drawRetainedView(
        graphics,
        ticket.x(),
        ticket.y(),
        width,
        height,
        view,
        view.focusTargets(),
        animationTimeNanos);
  }

  static void drawWalletTicket(
      Graphics2D graphics, TradingWorkstationLayoutV1.Bounds ticket, long animationTimeNanos) {
    drawAccountInspector(graphics, ticket, false, false, false, animationTimeNanos);
  }

  static void drawAccountInspector(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds ticket,
      boolean fullCalendar,
      boolean year,
      boolean percent,
      long animationTimeNanos) {
    int width = Math.max(1, Math.round(ticket.width()));
    int height = Math.max(1, Math.round(ticket.height()));
    if (fullCalendar) {
      AccountCalendarInspectorViewV1 view =
          new AccountCalendarInspectorViewV1(
              width, height, AccountFixtureContentV1.calendarInspector(year, percent));
      drawRetainedView(
          graphics,
          ticket.x(),
          ticket.y(),
          width,
          height,
          view,
          view.focusTargets(),
          animationTimeNanos);
    } else {
      AccountInspectorViewV1 view =
          new AccountInspectorViewV1(
              width, height, AccountFixtureContentV1.walletInspector(ignored -> {}));
      drawRetainedView(
          graphics,
          ticket.x(),
          ticket.y(),
          width,
          height,
          view,
          view.focusTargets(),
          animationTimeNanos);
    }
  }

  static void drawNumericInputModal(
      Graphics2D graphics, TradingWorkstationLayoutV1 layout, long animationTimeNanos) {
    float shellWidth = layout.header().width();
    float shellHeight = layout.windowHeight();
    int panelWidth = NumericInputModalV1.panelWidthFor(shellWidth);
    int panelHeight = NumericInputModalV1.panelHeightFor(shellHeight);
    NumericInputModalV1.Content content =
        TradingFormFixtureContentV1.numericInputDeposit(PreviewCopyV1::t, NO_ACTION);
    NumericInputModalV1 view =
        new NumericInputModalV1(panelWidth, panelHeight, content, new PreviewNoClipboard());
    UiRoot root = new UiRoot(new TradingModalScrimV1());
    Graphics2D modalGraphics = (Graphics2D) graphics.create();
    try {
      modalGraphics.clipRect(0, 0, Math.round(shellWidth), Math.round(shellHeight));
      Java2DUiRenderContext context = new Java2DUiRenderContext(modalGraphics, animationTimeNanos);
      UiRect viewport = UiRect.viewport(shellWidth, shellHeight);
      root.layout(viewport, context);
      root.openLayer(
          UiLayerKindV1.MODAL,
          view,
          UiRect.hostBounds(
              (shellWidth - panelWidth) * 0.5f,
              (shellHeight - panelHeight) * 0.5f,
              panelWidth,
              panelHeight),
          null);
      root.layout(viewport, context);
      root.paint(context);
    } finally {
      modalGraphics.dispose();
    }
  }

  private static void drawRetainedView(
      Graphics2D graphics,
      float x,
      float y,
      int width,
      int height,
      UiNode view,
      List<UiNode> focusTargets,
      long animationTimeNanos) {
    UiRoot root = new UiRoot(view);
    for (UiNode target : focusTargets) {
      root.registerFocusTarget(target);
    }
    Graphics2D viewGraphics = (Graphics2D) graphics.create();
    try {
      viewGraphics.translate(Math.round(x), Math.round(y));
      viewGraphics.clipRect(0, 0, width, height);
      Java2DUiRenderContext context = new Java2DUiRenderContext(viewGraphics, animationTimeNanos);
      root.layout(UiRect.viewport(width, height), context);
      root.paint(context);
      if (view instanceof TradingTicketViewV1) {
        PreviewReadOnlyDataV1.paintPorthole(
            viewGraphics, ((TradingTicketViewV1) view).portholeBounds(), animationTimeNanos);
      } else if (view instanceof TradingPanelViewV1) {
        PreviewReadOnlyDataV1.paintPorthole(
            viewGraphics, ((TradingPanelViewV1) view).portholeBounds(), animationTimeNanos);
      } else if (view instanceof RetainedPageViewV1) {
        PreviewReadOnlyDataV1.paintPorthole(
            viewGraphics, ((RetainedPageViewV1) view).portholeBounds(), animationTimeNanos);
      }
    } finally {
      viewGraphics.dispose();
    }
  }

  private static void drawOverlayPanel(
      Graphics2D graphics,
      float shellWidth,
      float shellHeight,
      int panelWidth,
      int panelHeight,
      UiLayerKindV1 kind,
      UiNode scrim,
      TradingFormContentV1 content,
      long animationTimeNanos) {
    TradingOverlayPanelV1 overlay =
        new TradingOverlayPanelV1(panelWidth, panelHeight, content, 10, 6);
    UiRoot root = new UiRoot(scrim);
    Graphics2D overlayGraphics = (Graphics2D) graphics.create();
    try {
      overlayGraphics.clipRect(0, 0, Math.round(shellWidth), Math.round(shellHeight));
      Java2DUiRenderContext context =
          new Java2DUiRenderContext(overlayGraphics, animationTimeNanos);
      UiRect viewport = UiRect.viewport(shellWidth, shellHeight);
      root.layout(viewport, context);
      root.openLayer(
          kind,
          overlay,
          UiRect.hostBounds(
              (shellWidth - panelWidth) * 0.5f,
              (shellHeight - panelHeight) * 0.5f,
              panelWidth,
              panelHeight),
          null);
      root.layout(viewport, context);
      root.paint(context);
    } finally {
      overlayGraphics.dispose();
    }
  }

  private static void noOp() {
    return;
  }

  private static final class PreviewNoClipboard
      implements org.sectorbourse.adapters.starsector.ui.framework.TradingTextFieldV1
          .ClipboardPort {
    @Override
    public String readText() {
      return "";
    }

    @Override
    public void writeText(String text) {
      return;
    }
  }
}
