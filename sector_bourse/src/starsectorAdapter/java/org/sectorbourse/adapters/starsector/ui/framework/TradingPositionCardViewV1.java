/*
 * 职责：为票据底部仓位卡提供统一背景、结构化指标行、平仓比例按钮和动作按钮的 retained 容器。
 * 输入/输出：固定宽高与交易表单内容输出可聚焦卡片；不读取或计算仓位。
 * 不变量：卡片背景先于内容绘制；子节点全部限制在卡片 bounds 内；全部控件身份由表单锁定。
 * 边界：不滚动、不执行平仓、不构造订单；调用方负责按 committed 快照生成内容。
 * 失败语义：非正尺寸在构造期拒绝；空内容由 TradingFormViewV1 拒绝。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 票据内共享的仓位卡 retained 视图。 */
public final class TradingPositionCardViewV1 extends UiContainer {
  private final int width;
  private final int height;
  private final TradingFormViewV1 form;
  private boolean hovered;

  public TradingPositionCardViewV1(int width, int height, TradingFormContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("position card requires positive width and height");
    }
    this.width = width;
    this.height = height;
    // 仓位卡空间有限，采用更紧凑但可扫描的内边距；内容超出高度时仍由父级票据约束，不创建第二个 ScrollView。
    form = new TradingFormViewV1(Objects.requireNonNull(content, "content"), 6, 2);
    addChild(form);
  }

  public Button action(String id) {
    return form.action(id);
  }

  public TradingTextFieldV1 textField(String id) {
    return form.textField(id);
  }

  public boolean hasTextField(String id) {
    return form.hasTextField(id);
  }

  public TradingSliderV1 slider(String id) {
    return form.slider(id);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The card owns the retained form and the ticket delegates lookups to it.")
  public TradingFormViewV1 form() {
    return form;
  }

  public List<UiNode> focusTargets() {
    return form.focusTargets();
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, height);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiLayoutPass.layoutChild(form, assignedBounds, context);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      setHovered(bounds().contains(event.x(), event.y()));
    }
    return false;
  }

  @Override
  protected void onPointerExit() {
    setHovered(false);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    UiTheme.Colors colors = context.theme().colors();
    float radius = UiRoundedGlassPaintV1.CARD_RADIUS;
    int surface =
        TradingWorkstationPaletteV1.mixRgb(
            colors.surface(), colors.info(), hovered ? 0.065f : 0.030f);
    UiRoundedGlassPaintV1.fillPanel(context, bounds(), surface, 1f, radius);
    UiRoundedGlassPaintV1.outlinePanel(
        context, bounds(), colors.info(), hovered ? 0.66f : 0.40f, hovered ? 1.25f : 1f, radius);
    super.paint(context);
  }

  private void setHovered(boolean value) {
    if (hovered == value) {
      return;
    }
    hovered = value;
    invalidate(bounds());
  }
}
