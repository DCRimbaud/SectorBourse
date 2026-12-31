/*
 * 职责：以单行切角装甲签显示短标签，供公司页状态、供给与覆盖筛选摘要复用。
 * 输入/输出：调用方提供已本地化文本与主题语义色；组件输出固定高度、可测量宽度的只读节点。
 * 不变量：文本不越出标签；进度或状态含义仍由文本表达，颜色只作辅助，不依赖颜色单独传意。
 * 边界：不读取业务数据、不执行点击、不换算配色；动作型标签由 Button 实现，不复用本节点。
 * 失败语义：空标签或非正高度在构造期拒绝；宽度不足时按真实测量结果省略而不是溢出。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 只读短标签；使用小切角而非圆角胶囊，与按钮和卡片共享同一装甲几何语言。 */
final class UiPillV1 extends UiContainer {
  static final int DEFAULT_HEIGHT = 22;
  private static final String FONT = "insignia15LTaa";
  private static final int FONT_SIZE = 12;
  private static final int HORIZONTAL_PADDING = 7;

  private final String label;
  private final int toneArgb;
  private final boolean filled;
  private final Text text;
  private final int height;

  UiPillV1(String label, int toneArgb, boolean filled) {
    this(label, toneArgb, filled, DEFAULT_HEIGHT);
  }

  UiPillV1(String label, int toneArgb, boolean filled, int height) {
    super(UiStyle.of().height(height));
    String checked = Objects.requireNonNull(label, "pill label").trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException("pill label must not be blank");
    }
    if (height <= 0) {
      throw new IllegalArgumentException("pill height must be positive");
    }
    this.label = checked;
    this.toneArgb = toneArgb;
    this.filled = filled;
    this.height = height;
    int ink = filled ? UiTheme.defaults().colors().inkFor(toneArgb) : toneArgb;
    text =
        new Text(
            UiStyle.of().fillWidth(true).fillHeight(true),
            checked,
            UiTextStyle.singleLine(FONT, FONT_SIZE)
                .alignment(UiTextAlignment.CENTER)
                .ellipsize(true),
            ink,
            1f);
    addChild(text);
  }

  String label() {
    return label;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    int desired =
        Math.max(
            30, (int) Math.ceil(context.textWidth(label, FONT) + HORIZONTAL_PADDING * 2f + 2f));
    return UiSizing.resolve(style(), widthSpec, heightSpec, desired, height);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiLayoutPass.layoutChild(
        text,
        UiRect.of(
            assignedBounds.x() + HORIZONTAL_PADDING,
            assignedBounds.y(),
            Math.max(1f, assignedBounds.width() - HORIZONTAL_PADDING * 2f),
            assignedBounds.height()),
        context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    int resolvedTone = toneArgb;
    float radius = Math.max(3f, Math.min(7f, bounds().height() * 0.32f));
    if (filled) {
      UiRoundedGlassPaintV1.fillArmor(context, bounds(), resolvedTone, 0.92f, radius);
    } else {
      UiRoundedGlassPaintV1.fillArmor(context, bounds(), resolvedTone, 0.12f, radius);
      UiRoundedGlassPaintV1.outlineArmor(context, bounds(), resolvedTone, 0.38f, 1f, radius);
    }
    super.paint(context);
  }
}
