/*
 * 职责：把同组表单内容包进单一圆角表面、语义底色和独立 hover 的分段面板。
 * 输入/输出：语义色与子表单节点输出唯一 retained 容器；不读取业务值、不创建第二个滚动 owner。
 * 不变量：圆角与主题 token 保持一致；hover 只改变颜色，不移动子节点布局或命中区。
 * 边界：只负责视觉分段，不注册动作、不格式化文案、不拥有焦点或滚动状态。
 * 失败语义：空语义色在构造期拒绝；无子节点时保持透明且不产生伪动作。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 交易票据和侧栏共用的分段面板容器。 */
final class TradingFormGroupViewV1 extends UiContainer {
  private static final int PADDING = 8;
  private static final int GAP = 4;

  private final TradingFormContentV1.ToneV1 tone;
  private final Column column;
  private boolean hovered;

  TradingFormGroupViewV1(TradingFormContentV1.ToneV1 tone) {
    super(UiStyle.of().fillWidth(true));
    this.tone = Objects.requireNonNull(tone, "tone");
    column = new Column(UiStyle.of().fillWidth(true).padding(PADDING).gap(GAP));
    addChild(column);
  }

  void addBlock(UiNode block) {
    column.addChild(Objects.requireNonNull(block, "block"));
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    return column.measure(widthSpec, heightSpec, context);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiLayoutPass.layoutChild(column, assignedBounds, context);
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
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    int accent = tone.argb();
    float radius = UiRoundedGlassPaintV1.CARD_RADIUS;
    int surface =
        TradingWorkstationPaletteV1.mixRgb(colors.surface(), accent, hovered ? 0.070f : 0.035f);
    UiRoundedGlassPaintV1.fillPanel(context, bounds(), surface, 1f, radius);
    UiRoundedGlassPaintV1.outlinePanel(
        context, bounds(), accent, hovered ? 0.68f : 0.42f, hovered ? 1.25f : 1f, radius);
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
