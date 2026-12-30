/*
 * 职责：为 Java2D 示意构造共享数值输入、退出计划、票据与仓位卡 retained 视图并绘制同一节点树。
 * 输入/输出：预览 Graphics2D、工作台布局和示意值输出像素；不读取游戏、存档或运行时。
 * 不变量：模态遮罩、面板、输入、按钮和分段控件全部由共享组件测量、布局和绘制。
 * 边界：只用于 LAYOUT SCHEMATIC 预检，不证明真实字体、GL、IME 或命中。
 * 失败语义：共享视图拒绝非法尺寸时直接抛出，不能吞错生成伪通过图片。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.List;
import org.sectorbourse.adapters.starsector.ui.framework.NumericInputModalV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingModalScrimV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingOverlayPanelV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingPanelViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingTicketViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerKindV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;

/** 预览端的共享交易输入与仓位面板示意入口。 */
final class PreviewTradingControlsV1 {
  private static final int PREVIEW_POSITION_LABEL_WIDTH = 72;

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
        exitPlanExampleContent(),
        animationTimeNanos);
  }

  static void drawTicket(
      Graphics2D graphics, TradingWorkstationLayoutV1.Bounds ticket, long animationTimeNanos) {
    int width = Math.max(1, Math.round(ticket.width()));
    int height = Math.max(1, Math.round(ticket.height()));
    TradingTicketViewV1 view = new TradingTicketViewV1(width, height, ticketContent(width, height));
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

  static void drawOrderSide(
      Graphics2D graphics,
      TradingWorkstationLayoutV1.Bounds ticket,
      boolean orderHistory,
      long animationTimeNanos) {
    int width = Math.max(1, Math.round(ticket.width()));
    int height = Math.max(1, Math.round(ticket.height()));
    TradingPanelViewV1 view =
        new TradingPanelViewV1(width, height, orderSideContent(orderHistory), 8, 5);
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
    int width = Math.max(1, Math.round(ticket.width()));
    int height = Math.max(1, Math.round(ticket.height()));
    TradingPanelViewV1 view = new TradingPanelViewV1(width, height, walletTicketContent(), 10, 6);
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

  static void drawNumericInputModal(
      Graphics2D graphics, TradingWorkstationLayoutV1 layout, long animationTimeNanos) {
    float shellWidth = layout.header().width();
    float shellHeight = layout.windowHeight();
    int panelWidth = NumericInputModalV1.panelWidthFor(shellWidth);
    int panelHeight = NumericInputModalV1.panelHeightFor(shellHeight);
    NumericInputModalV1.Content content =
        new NumericInputModalV1.Content(
            "存入金额",
            "1000",
            TextInputStateV1.ModeV1.POSITIVE_INTEGER,
            "输入整数信用点。",
            "直接键入替换默认值 · Enter 确认 · Esc 取消",
            "清空",
            "取消",
            "提交",
            ignored -> noOp(),
            ignored -> noOp(),
            PreviewTradingControlsV1::noOp);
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

  private static TradingFormContentV1 exitPlanExampleContent() {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.TITLE, TradingFormContentV1.ToneV1.ACCENT, "仓位退出计划"));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            "仅在触发后提交退出订单。"));
    // 三组内容与生产 Presenter 保持同序：计划类型 → 触发条件 → 执行设置。
    // 快捷档位是独立按钮，不再使用在窄宽度下难以精准拖动、且拖拽会反复重排的滑杆。
    blocks.add(
        TradingFormContentV1.group(
            "preview-exit-mode-group",
            TradingFormContentV1.ToneV1.ACCENT,
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION, TradingFormContentV1.ToneV1.MUTED, "计划类型"),
            TradingFormContentV1.row(
                32,
                4,
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-mode-take-profit",
                        "固定止盈",
                        true,
                        true,
                        TradingFormContentV1.ToneV1.ACCENT),
                    1f,
                    72),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-mode-stop-loss",
                        "固定止损",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.TEXT),
                    1f,
                    72),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-mode-trailing",
                        "移动止损",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.TEXT),
                    1f,
                    72))));
    blocks.add(
        TradingFormContentV1.group(
            "preview-exit-trigger-group",
            TradingFormContentV1.ToneV1.INFO,
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION, TradingFormContentV1.ToneV1.MUTED, "触发条件"),
            TradingFormContentV1.row(
                30,
                4,
                TradingFormContentV1.textCell(
                        TradingFormContentV1.TextRoleV1.CAPTION,
                        TradingFormContentV1.ToneV1.MUTED,
                        "触发依据",
                        0.72f,
                        62,
                        UiTextAlignment.LEFT)
                    .withFixedWidth(TradingWorkstationMetricsV1.FORM_WIDE_LABEL_WIDTH),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-basis-percent",
                        "收益 %",
                        true,
                        true,
                        TradingFormContentV1.ToneV1.ACCENT),
                    1f,
                    76),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-basis-price",
                        "指定价格",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.TEXT),
                    1f,
                    76)),
            TradingFormContentV1.row(
                30,
                4,
                TradingFormContentV1.textCell(
                        TradingFormContentV1.TextRoleV1.CAPTION,
                        TradingFormContentV1.ToneV1.MUTED,
                        "目标幅度 (%)",
                        0.72f,
                        62,
                        UiTextAlignment.LEFT)
                    .withFixedWidth(TradingWorkstationMetricsV1.FORM_WIDE_LABEL_WIDTH),
                TradingFormContentV1.textFieldCell(
                    textInput(
                        "preview-exit-percent-input",
                        "10",
                        "10",
                        TextInputStateV1.ModeV1.POSITIVE_DECIMAL),
                    2.2f,
                    100)),
            TradingFormContentV1.row(
                28,
                4,
                TradingFormContentV1.textCell(
                        TradingFormContentV1.TextRoleV1.CAPTION,
                        TradingFormContentV1.ToneV1.MUTED,
                        "快捷幅度",
                        0.72f,
                        62,
                        UiTextAlignment.LEFT)
                    .withFixedWidth(TradingWorkstationMetricsV1.FORM_WIDE_LABEL_WIDTH),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-percent-preset-500",
                        "5%",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.TEXT),
                    1f,
                    42),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-percent-preset-1000",
                        "10%",
                        true,
                        true,
                        TradingFormContentV1.ToneV1.ACCENT),
                    1f,
                    42),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-percent-preset-2000",
                        "20%",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.TEXT),
                    1f,
                    42),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-percent-preset-5000",
                        "50%",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.TEXT),
                    1f,
                    42)),
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.TEXT,
                "保证金收益达到 +10%（有效杠杆 2.00x）时触发；预计触发价为 1436.09。")));
    blocks.add(
        TradingFormContentV1.group(
            "preview-exit-execution-group",
            TradingFormContentV1.ToneV1.ACCENT,
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION, TradingFormContentV1.ToneV1.MUTED, "执行设置"),
            TradingFormContentV1.row(
                28,
                4,
                TradingFormContentV1.textCell(
                        TradingFormContentV1.TextRoleV1.CAPTION,
                        TradingFormContentV1.ToneV1.MUTED,
                        "退出比例",
                        0.72f,
                        62,
                        UiTextAlignment.LEFT)
                    .withFixedWidth(TradingWorkstationMetricsV1.FORM_WIDE_LABEL_WIDTH),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-ratio-25",
                        "25%",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.TEXT),
                    1f,
                    42),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-ratio-50",
                        "50%",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.TEXT),
                    1f,
                    42),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-ratio-75",
                        "75%",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.TEXT),
                    1f,
                    42),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-ratio-100",
                        "全部",
                        true,
                        true,
                        TradingFormContentV1.ToneV1.ACCENT),
                    1f,
                    42),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-quantity-edit",
                        "自定义",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.INFO),
                    0.9f,
                    48)),
            TradingFormContentV1.text(
                "preview-exit-quantity",
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.ACCENT,
                "100% / 100 股",
                UiTextAlignment.LEFT),
            TradingFormContentV1.row(
                28,
                4,
                TradingFormContentV1.textCell(
                        TradingFormContentV1.TextRoleV1.CAPTION,
                        TradingFormContentV1.ToneV1.MUTED,
                        "有效期",
                        0.72f,
                        62,
                        UiTextAlignment.LEFT)
                    .withFixedWidth(TradingWorkstationMetricsV1.FORM_WIDE_LABEL_WIDTH),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-tif-day",
                        "当日有效",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.TEXT),
                    1f,
                    56),
                TradingFormContentV1.buttonCell(
                    action(
                        "preview-exit-tif-gtc",
                        "撤单前有效",
                        true,
                        true,
                        TradingFormContentV1.ToneV1.ACCENT),
                    1f,
                    56))));
    blocks.add(
        TradingFormContentV1.row(
            32,
            5,
            TradingFormContentV1.buttonCell(
                action("preview-exit-cancel", "取消", true, false, TradingFormContentV1.ToneV1.MUTED),
                1f,
                80),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-exit-apply",
                    "创建自动退出计划",
                    true,
                    true,
                    TradingFormContentV1.ToneV1.ACCENT),
                1.4f,
                120)));
    return new TradingFormContentV1(blocks);
  }

  private static TradingTicketViewV1.Content ticketContent(int width, int height) {
    boolean compact = height < 560;
    boolean marginTicket = Boolean.getBoolean("sxb.preview.marginTicket");
    // 仓位卡只容纳五行键值表、自动退出摘要、比例与动作控件；固定按内容高度提交，
    // 多出的垂直空间由 TradingTicketViewV1 自动归还给上方舷窗。
    int cardHeight = 208;
    List<TradingFormContentV1.BlockV1> form = new ArrayList<TradingFormContentV1.BlockV1>();
    if (!compact) {
      form.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.MUTED, "下单票据"));
    }
    form.add(
        TradingFormContentV1.row(
            28,
            6,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.BODY,
                TradingFormContentV1.ToneV1.TEXT,
                PreviewCatalogSampleV1.DEFAULT_COMPANY,
                3f,
                130,
                UiTextAlignment.LEFT,
                PlayerFactionColorPresetV1.PURPLE.argb()),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.VALUE,
                TradingFormContentV1.ToneV1.ACCENT,
                "1367.70",
                1f,
                52,
                UiTextAlignment.RIGHT)));
    form.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            "买价 1367.10   卖价 1368.30   价差 1.20"));
    form.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            marginTicket ? "初始保证金 68.39K cr  上限 100  强平 996.00" : "订单预占 136.77K cr"));
    int quoteEnd = form.size();
    form.add(
        TradingFormContentV1.row(
            30,
            5,
            TradingFormContentV1.buttonCell(
                action(
                    "preview-ticket-buy", "做多", true, true, TradingFormContentV1.ToneV1.POSITIVE),
                1f),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-ticket-sell", "做空", true, false, TradingFormContentV1.ToneV1.NEGATIVE),
                1f)));
    if (marginTicket) {
      form.add(
          TradingFormContentV1.row(
              28,
              5,
              TradingFormContentV1.buttonCell(
                  action(
                      "preview-ticket-financing",
                      "保证金 2.0x",
                      true,
                      true,
                      TradingFormContentV1.ToneV1.ACCENT),
                  1f,
                  96),
              TradingFormContentV1.sliderCell(
                  new TradingFormContentV1.SliderSpecV1(
                      "preview-ticket-leverage",
                      2,
                      4,
                      1,
                      4,
                      new int[] {2, 3, 4},
                      TradingFormContentV1.ToneV1.ACCENT,
                      true,
                      (value, committed) -> noOp()),
                  1.7f,
                  80)));
    } else {
      form.add(
          TradingFormContentV1.row(
              28,
              0,
              TradingFormContentV1.buttonCell(
                  action(
                      "preview-ticket-financing",
                      "现金",
                      true,
                      false,
                      TradingFormContentV1.ToneV1.MUTED),
                  1f,
                  120)));
    }
    int directionEnd = form.size();
    form.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.CONTROL_HEIGHT,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    "类型",
                    1f,
                    36,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-ticket-market", "市价", true, true, TradingFormContentV1.ToneV1.ACCENT),
                1f),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-ticket-limit", "限价", true, false, TradingFormContentV1.ToneV1.MUTED),
                1f)));
    form.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.CONTROL_HEIGHT,
            5,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    "数量",
                    1f,
                    34,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                    action(
                        "preview-ticket-qty-minus",
                        "-",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.MUTED),
                    1f,
                    TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH),
            TradingFormContentV1.textFieldCell(
                textInput(
                    "preview-ticket-qty-input",
                    "100",
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER),
                3f,
                64),
            TradingFormContentV1.buttonCell(
                    action(
                        "preview-ticket-qty-plus",
                        "+",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.MUTED),
                    1f,
                    TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)));
    form.add(
        TradingFormContentV1.row(
            28,
            0,
            TradingFormContentV1.buttonCell(
                action("preview-ticket-max", "全部", true, false, TradingFormContentV1.ToneV1.MUTED),
                1f,
                120)));
    int orderEnd = form.size();
    form.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.CONTROL_HEIGHT,
            3,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    "执行",
                    1f,
                    36,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-ticket-auto", "智能执行", true, true, TradingFormContentV1.ToneV1.ACCENT),
                1f,
                42),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-ticket-day", "当日有效", true, false, TradingFormContentV1.ToneV1.MUTED),
                1f,
                42),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-ticket-gtc", "撤单前有效", true, false, TradingFormContentV1.ToneV1.MUTED),
                1f,
                42)));
    form.add(
        TradingFormContentV1.row(
            20,
            6,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                marginTicket ? "可用保证金 612.40K cr" : "可用现金 824.20K cr",
                1f,
                80,
                UiTextAlignment.LEFT),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.INFO,
                "预计成交额 136.77K cr",
                1f,
                80,
                UiTextAlignment.LEFT)));
    if (!compact) {
      form.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              "逐日执行，每日使用不超过 10% 流动性，余额自动跨日。"));
    }
    form.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.PRIMARY_CONTROL_HEIGHT,
            0,
            TradingFormContentV1.buttonCell(
                action(
                    "preview-ticket-submit",
                    "智能 买入",
                    true,
                    true,
                    TradingFormContentV1.ToneV1.POSITIVE),
                1f)));
    form.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            "持仓 100   持仓均价 1326.00"));
    form.add(TradingFormContentV1.signalBalance(533_500L, 43_200L));
    List<TradingFormContentV1.BlockV1> groupedForm = new ArrayList<TradingFormContentV1.BlockV1>();
    groupedForm.add(
        TradingFormContentV1.group(
            "preview-ticket-quote", TradingFormContentV1.ToneV1.ACCENT, form.subList(0, quoteEnd)));
    groupedForm.add(
        TradingFormContentV1.group(
            "preview-ticket-direction",
            TradingFormContentV1.ToneV1.POSITIVE,
            form.subList(quoteEnd, directionEnd)));
    groupedForm.add(
        TradingFormContentV1.group(
            "preview-ticket-order",
            TradingFormContentV1.ToneV1.INFO,
            form.subList(directionEnd, orderEnd)));
    groupedForm.add(
        TradingFormContentV1.group(
            "preview-ticket-action",
            TradingFormContentV1.ToneV1.ACCENT,
            form.subList(orderEnd, form.size())));

    // 仓位卡使用五行四列键值表；数值列右对齐，释放出的高度由上方票据滚动区和舷窗复用。
    List<TradingFormContentV1.BlockV1> card = new ArrayList<TradingFormContentV1.BlockV1>();
    card.add(
        previewPositionRow(
            "当前仓位",
            "多",
            TradingFormContentV1.ToneV1.POSITIVE,
            "数量",
            "100 股",
            TradingFormContentV1.ToneV1.TEXT));
    card.add(
        previewPositionRow(
            "盈亏",
            "+4.17K cr",
            TradingFormContentV1.ToneV1.POSITIVE,
            "回报率",
            "+6.29%",
            TradingFormContentV1.ToneV1.POSITIVE));
    card.add(
        previewPositionRow(
            "保证金",
            "68.39K cr",
            TradingFormContentV1.ToneV1.TEXT,
            PreviewCopyV1.english() ? "Lev" : "杠杆",
            "2.00x",
            TradingFormContentV1.ToneV1.TEXT));
    card.add(
        previewPositionRow(
            PreviewCopyV1.english() ? "Ratio" : "保证金率",
            "184.20%",
            TradingFormContentV1.ToneV1.TEXT,
            "强平价",
            "无",
            TradingFormContentV1.ToneV1.TEXT));
    card.add(
        previewPositionRow(
            "开仓价",
            "1326.00",
            TradingFormContentV1.ToneV1.TEXT,
            "标记价",
            "1367.70",
            TradingFormContentV1.ToneV1.TEXT));
    card.add(
        TradingFormContentV1.row(
            20,
            6,
            previewPositionLabel("自动退出"),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.BODY,
                TradingFormContentV1.ToneV1.INFO,
                "止盈 1535.00 +12.23%",
                1f,
                120,
                UiTextAlignment.LEFT)));
    card.add(TradingFormContentV1.divider());
    card.add(
        TradingFormContentV1.row(
            26,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    "平仓",
                    0.64f,
                    36,
                    UiTextAlignment.LEFT)
                .withFixedWidth(PREVIEW_POSITION_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-position-close-ratio-25",
                    "25%",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.TEXT),
                1f,
                34),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-position-close-ratio-50",
                    "50%",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.TEXT),
                1f,
                34),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-position-close-ratio-75",
                    "75%",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.TEXT),
                1f,
                34),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-position-close-ratio-100",
                    "全部",
                    true,
                    true,
                    TradingFormContentV1.ToneV1.ACCENT),
                1f,
                34)));
    card.add(
        TradingFormContentV1.row(
            28,
            4,
            TradingFormContentV1.buttonCell(
                action(
                    "preview-position-exit-plan",
                    "自动退出",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.WARNING),
                1f,
                72),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-position-close",
                    "填入平仓单",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.ACCENT),
                1f,
                72)));
    return new TradingTicketViewV1.Content(
        new TradingFormContentV1(groupedForm), new TradingFormContentV1(card), cardHeight);
  }

  private static TradingFormContentV1 orderSideContent(boolean history) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.MUTED, "订单控制"));
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.INFO,
            history ? "订单历史 126   已完成 4   已撤销 2" : "活动委托 7   买入 4   卖出 3"));
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            "订单预占 12.45K cr   现金余额 824.20K cr"));
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.SUCCESS,
            "风险 健康   保证金比例 184.2%"));
    blocks.add(TradingFormContentV1.divider());
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.MUTED, "已选委托"));
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.TITLE,
            TradingFormContentV1.ToneV1.ACCENT,
            PreviewCatalogSampleV1.DEFAULT_COMPANY,
            PlayerFactionColorPresetV1.PURPLE.argb()));
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.BODY,
            history ? TradingFormContentV1.ToneV1.MUTED : TradingFormContentV1.ToneV1.POSITIVE,
            history ? "买入  限价  已完成" : "买入  限价  活动中"));
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            history ? "数量 100/100   已成交 100" : "数量 40/100   已成交 60"));
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.INFO,
            "触发 91.20   有效期 当日有效"));
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            history ? "终态订单不可撤单，不产生新的预占" : "订单预占 3.65K cr"));
    if (!history) {
      blocks.add(
          TradingFormContentV1.row(
              30,
              0,
              TradingFormContentV1.buttonCell(
                  action(
                      "preview-cancel-order",
                      "撤单",
                      true,
                      false,
                      TradingFormContentV1.ToneV1.NEGATIVE),
                  1f,
                  120)));
    }
    return new TradingFormContentV1(blocks);
  }

  private static TradingFormContentV1 walletTicketContent() {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        formText(TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.MUTED, "账户"));
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.VALUE,
            TradingFormContentV1.ToneV1.ACCENT,
            "920.20K cr"));
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            "现金余额 824.20K cr   订单预占 12.45K cr\n可提取 612.40K cr"));
    blocks.add(TradingFormContentV1.divider());
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.SECTION, TradingFormContentV1.ToneV1.MUTED, "资金划转"));
    blocks.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.CONTROL_HEIGHT,
            4,
            formTextCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    "存入金额",
                    1f,
                    70,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LONG_LABEL_WIDTH),
            TradingFormContentV1.textFieldCell(
                textInput(
                    "preview-wallet-deposit-input",
                    "1000",
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER),
                2.1f,
                72),
            TradingFormContentV1.buttonCell(
                    action(
                        "preview-wallet-deposit-submit",
                        "存入",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.POSITIVE),
                    1f,
                    76)
                .withFixedWidth(76)));
    blocks.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.CONTROL_HEIGHT,
            4,
            formTextCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    "提取金额",
                    1f,
                    70,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LONG_LABEL_WIDTH),
            TradingFormContentV1.textFieldCell(
                textInput(
                    "preview-wallet-withdraw-input",
                    "1000",
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER),
                2.1f,
                72),
            TradingFormContentV1.buttonCell(
                    action(
                        "preview-wallet-withdraw-submit",
                        "提取",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.INFO),
                    1f,
                    76)
                .withFixedWidth(76)));
    blocks.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.CONTROL_HEIGHT,
            5,
            TradingFormContentV1.buttonCell(
                action(
                    "preview-wallet-deposit",
                    "存入 1.00K cr",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.POSITIVE),
                1f,
                72),
            TradingFormContentV1.buttonCell(
                action(
                    "preview-wallet-withdraw",
                    "提取 1.00K cr",
                    true,
                    false,
                    TradingFormContentV1.ToneV1.TEXT),
                1f,
                72)));
    blocks.add(TradingFormContentV1.divider());
    blocks.add(
        formText(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.INFO,
            "持仓价值 318.09K cr   活动订单 7"));
    return new TradingFormContentV1(blocks);
  }

  private static TradingFormContentV1.ActionV1 action(
      String id,
      String label,
      boolean enabled,
      boolean selected,
      TradingFormContentV1.ToneV1 tone) {
    return new TradingFormContentV1.ActionV1(
        id, PreviewCopyV1.t(label), enabled, selected, tone, PreviewTradingControlsV1::noOp);
  }

  private static TradingFormContentV1.TextBlockV1 formText(
      TradingFormContentV1.TextRoleV1 role, TradingFormContentV1.ToneV1 tone, String value) {
    return TradingFormContentV1.text(role, tone, PreviewCopyV1.t(value));
  }

  private static TradingFormContentV1.TextBlockV1 formText(
      TradingFormContentV1.TextRoleV1 role,
      TradingFormContentV1.ToneV1 tone,
      String value,
      int colorArgb) {
    return TradingFormContentV1.text(role, tone, PreviewCopyV1.t(value), colorArgb);
  }

  private static TradingFormContentV1.CellV1 formTextCell(
      TradingFormContentV1.TextRoleV1 role,
      TradingFormContentV1.ToneV1 tone,
      String value,
      float fluidWeight,
      int minimumWidth,
      UiTextAlignment alignment) {
    return TradingFormContentV1.textCell(
        role, tone, PreviewCopyV1.t(value), fluidWeight, minimumWidth, alignment);
  }

  /** 仓位表标签锁定列宽，保证左右两组的数值起点逐行对齐。 */
  private static TradingFormContentV1.CellV1 previewPositionLabel(String text) {
    return TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            text,
            1f,
            PREVIEW_POSITION_LABEL_WIDTH,
            UiTextAlignment.LEFT)
        .withFixedWidth(PREVIEW_POSITION_LABEL_WIDTH);
  }

  /** 预览仓位表的一行四列键值布局；数值统一右对齐，便于纵向比较。 */
  private static TradingFormContentV1.BlockV1 previewPositionRow(
      String leftLabel,
      String leftValue,
      TradingFormContentV1.ToneV1 leftTone,
      String rightLabel,
      String rightValue,
      TradingFormContentV1.ToneV1 rightTone) {
    return TradingFormContentV1.row(
        20,
        6,
        previewPositionLabel(leftLabel),
        TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.BODY,
            leftTone,
            leftValue,
            1f,
            48,
            UiTextAlignment.RIGHT),
        previewPositionLabel(rightLabel),
        TradingFormContentV1.textCell(
            TradingFormContentV1.TextRoleV1.BODY,
            rightTone,
            rightValue,
            1f,
            48,
            UiTextAlignment.RIGHT));
  }

  private static TradingFormContentV1.TextInputSpecV1 textInput(
      String id, String initialValue, String placeholder, TextInputStateV1.ModeV1 mode) {
    return new TradingFormContentV1.TextInputSpecV1(
        id,
        initialValue,
        PreviewCopyV1.t(placeholder),
        mode,
        true,
        new TradingFormContentV1.TextInputListenerV1() {
          @Override
          public void changed(String value) {
            return;
          }
        },
        null);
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
