/*
 * 职责：把交易表单封装为带统一圆角表面、单一描边和唯一滚动 owner 的浮层面板。
 * 输入/输出：固定宽高与表单内容输出 retained 面板；动作、滑杆和文本查询转发给内部表单。
 * 不变量：面板尺寸与内部滚动区一致；背景先于子节点绘制；图标不依赖外部字体或纹理。
 * 边界：不选择绝对坐标、不打开层栈、不读取业务状态；宿主负责 Modal/Popover 放置和输入。
 * 失败语义：非正尺寸或重复 ID 由构造期和 TradingPanelViewV1 拒绝。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 退出计划 Modal 与示意预览共用的 retained 浮层面板。 */
public final class TradingOverlayPanelV1 extends UiContainer {
  private final int width;
  private final int height;
  private final TradingPanelViewV1 panel;

  public TradingOverlayPanelV1(
      int width, int height, TradingFormContentV1 content, int padding, int gap) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("overlay panel requires positive width and height");
    }
    this.width = width;
    this.height = height;
    panel =
        new TradingPanelViewV1(
            width, height, Objects.requireNonNull(content, "content"), padding, gap, false);
    addChild(panel);
  }

  /** 根据根视口计算退出计划面板宽度；运行时和预览共用。 */
  public static int exitPlanWidthFor(float rootWidth) {
    return Math.round(
        Math.max(
            1f,
            Math.min(Math.max(1f, rootWidth), Math.min(600f, Math.max(460f, rootWidth - 56f)))));
  }

  /** 根据根视口计算共享 Modal 面板宽度；运行时和预览共用。 */
  public static int modalWidthFor(float rootWidth) {
    return Math.round(
        Math.max(
            1f,
            Math.min(Math.max(1f, rootWidth), Math.min(560f, Math.max(420f, rootWidth - 56f)))));
  }

  /** 根据根视口计算退出计划面板高度；运行时和预览共用。 */
  public static int exitPlanHeightFor(float rootHeight) {
    // 分组后的退出计划实际内容约 490 逻辑像素；固定到 620 会在按钮下方留下
    // 大块空白。保留 496–520 的内容预算，极端小视口仍由面板内部 ScrollView 兜底。
    return Math.round(
        Math.max(
            1f,
            Math.min(Math.max(1f, rootHeight), Math.min(520f, Math.max(496f, rootHeight - 72f)))));
  }

  /** 根据根视口计算共享 Modal 面板高度；运行时和预览共用。 */
  public static int modalHeightFor(float rootHeight) {
    return Math.round(
        Math.max(
            1f,
            Math.min(Math.max(1f, rootHeight), Math.min(500f, Math.max(430f, rootHeight - 72f)))));
  }

  /** 多状态确认/失败反馈共用的紧凑 Modal 高度；与预览共同消费同一预算。 */
  public static int compactModalHeightFor(float rootHeight) {
    return Math.round(
        Math.max(
            1f,
            Math.min(Math.max(1f, rootHeight), Math.min(340f, Math.max(300f, rootHeight - 72f)))));
  }

  public Button action(String id) {
    return panel.action(id);
  }

  public TradingTextFieldV1 textField(String id) {
    return panel.textField(id);
  }

  public boolean hasTextField(String id) {
    return panel.hasTextField(id);
  }

  public TradingSliderV1 slider(String id) {
    return panel.slider(id);
  }

  public Text text(String id) {
    return panel.form().text(id);
  }

  public boolean hasText(String id) {
    return panel.form().hasText(id);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The panel owns the retained form and callers inspect stable nodes.")
  public TradingFormViewV1 form() {
    return panel.form();
  }

  public List<UiNode> focusTargets() {
    return panel.focusTargets();
  }

  @Override
  protected boolean usesRootFocusRing() {
    return false;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, height);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiLayoutPass.layoutChild(panel, assignedBounds, context);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float radius = UiRoundedGlassPaintV1.modalRadius(context);
    // Modal 本体必须完全不透明：原先分两次 97.5%+2.5% 叠加，底层内容仍会透出一点形成“脏玻璃”。
    // 把 2.5% 色调预先混成不透明表面色，再用 100% 填充，视觉保持同色但底层文字和光束彻底被遮挡。
    int modalSurface =
        TradingWorkstationPaletteV1.mixRgb(colors.surfaceAlternate(), colors.focus(), 0.025f);
    UiRoundedGlassPaintV1.fillPanel(context, bounds(), modalSurface, 1f, radius);
    UiRoundedGlassPaintV1.outlinePanel(context, bounds(), colors.focus(), 0.88f, 1.25f, radius);
    super.paint(context);
  }
}
