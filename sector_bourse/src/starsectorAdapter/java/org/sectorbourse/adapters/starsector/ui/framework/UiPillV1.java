/*
 * 职责：以单行切角装甲签显示短标签，供公司页状态、供给与覆盖筛选摘要复用。
 * 输入/输出：调用方提供已本地化文本与主题语义色；组件输出固定高度、可测量宽度的只读节点。
 * 不变量：文本不越出标签；进度或状态含义仍由文本表达，颜色只作辅助，不依赖颜色单独传意。
 * 边界：不读取业务数据、不执行点击、不换算配色；动作型标签由 Button 实现，不复用本节点。
 * 失败语义：空标签或非正高度在构造期拒绝；宽度不足时按真实测量结果省略而不是溢出。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 只读短标签；使用小切角而非圆角胶囊，与按钮和卡片共享同一装甲几何语言。 */
final class UiPillV1 extends UiContainer {
  // 只读状态签同样使用三层实体装甲，21–25px 的旧高度会被上下环带吃掉面层。
  // 统一到 28px 并改用可读的逻辑字号后，完整字形与 1px 呼吸量仍留在面层内部，不再压住装甲边。
  static final int DEFAULT_HEIGHT = 28;
  private static final String FONT = "default11";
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
    UiTheme.Colors initialColors = UiTheme.defaults().colors();
    int initialFace = chipSurface(initialColors, toneArgb, filled);
    int initialInk =
        filled
            ? initialColors.inkFor(initialFace)
            : initialColors.readableText(toneArgb, initialFace);
    text =
        new Text(
            UiStyle.of().fillWidth(true).fillHeight(true),
            checked,
            UiTextStyle.singleLine(FONT, FONT_SIZE)
                .alignment(UiTextAlignment.CENTER)
                .ellipsize(true),
            initialInk,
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
    UiTheme.Colors colors = context.theme().colors();
    // 实心签与轻染签都先把语义色合成到当前主题表面，再把同一不透明结果同时交给
    // 装甲面层和文字对比度计算；这样主题切换、缩放透明层或父背景变化都不会让文字落色偏差。
    int face = chipSurface(colors, toneArgb, filled);
    int ink = filled ? colors.inkFor(face) : colors.readableText(toneArgb, face);
    text.setColorArgb(ink);
    float radius = Math.max(3f, Math.min(7f, bounds().height() * 0.32f));
    // 标签也走共享三层实体装甲板：语义色只控制面层与外圈混色，不再退化为平底加细框；
    // 20–22px 的高度由共享几何自动收窄环带，文字上下安全区保持不变。
    UiRoundedGlassPaintV1.fillPanel(
        context, bounds(), face, 1f, radius, toneArgb, filled ? 0.34f : 0.44f);
    super.paint(context);
  }

  /** 面层始终是不透明预合成色，构造期与绘制期共用同一公式，避免主题切换后文字对比度漂移。 */
  private static int chipSurface(UiTheme.Colors colors, int toneArgb, boolean filled) {
    return TradingWorkstationPaletteV1.mixRgb(colors.surface(), toneArgb, filled ? 0.92f : 0.12f);
  }
}
