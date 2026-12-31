/*
 * 职责：把多空权重绘制成共享 retained 圆角 PK 条，只显示比例条和主题语义色。
 * 输入/输出：不可变 PK 内容与当前主题上下文输出双侧比例轨道。
 * 不变量：颜色只取当前主题的 positive/negative 语义色；无权重时只画中性轨道，不伪造方向。
 * 边界：不读取配置、市场、公司数据或本地化资源；不绘制标题、百分比数字或图例。
 * 失败语义：非法权重由内容构造拒绝；零尺寸不绘制。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 公司研究页与交易票据共用的多空 PK 条。 */
final class SignalBalanceViewV1 extends UiNode {
  static final int HEIGHT = 16;
  private static final int BAR_TOP = 2;
  private static final int BAR_HEIGHT = 11;

  private final SignalBalanceContentV1 content;

  SignalBalanceViewV1(SignalBalanceContentV1 content) {
    super(UiStyle.of().fillWidth(true).height(HEIGHT));
    this.content = Objects.requireNonNull(content, "content");
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, 0, HEIGHT);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    UiRect bounds = bounds();
    if (!bounds.isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    UiRect track = UiRect.of(bounds.x(), bounds.y() + BAR_TOP, bounds.width(), BAR_HEIGHT);
    float radius = BAR_HEIGHT * 0.5f;
    UiRoundedGlassPaintV1.fillArmor(context, track, colors.rail(), 1f, radius);
    UiRoundedGlassPaintV1.outlineArmor(context, track, colors.border(), 0.55f, 1f, radius);

    long bullishWeight = content.bullishWeight();
    long bearishWeight = content.bearishWeight();
    if (bullishWeight > 0L || bearishWeight > 0L) {
      paintWeights(
          context,
          track,
          radius,
          bullishWeight,
          bearishWeight,
          colors.positive(),
          colors.negative());
    } else {
      float centerX = bounds.x() + bounds.width() * 0.5f;
      context.drawLine(
          centerX,
          track.y() + 2f,
          centerX,
          track.y() + track.height() - 2f,
          colors.border(),
          1f,
          0.85f);
    }
  }

  private static void paintWeights(
      UiRenderContext context,
      UiRect track,
      float radius,
      long bullishWeight,
      long bearishWeight,
      int bullishColor,
      int bearishColor) {
    float inset = 1f;
    UiRect inner =
        UiRect.of(
            track.x() + inset,
            track.y() + inset,
            Math.max(1f, track.width() - inset * 2f),
            Math.max(1f, track.height() - inset * 2f));
    if (bullishWeight == 0L) {
      UiRoundedGlassPaintV1.fillArmor(context, inner, bearishColor, 0.88f, radius - inset);
      return;
    }
    if (bearishWeight == 0L) {
      UiRoundedGlassPaintV1.fillArmor(context, inner, bullishColor, 0.88f, radius - inset);
      return;
    }
    float dividerGap = 4f;
    float usable = Math.max(2f, inner.width() - dividerGap);
    double bullish = (double) bullishWeight;
    double bearish = (double) bearishWeight;
    int bullishWidth =
        Math.max(
            2,
            Math.min(
                Math.max(2, Math.round(usable) - 2),
                (int) Math.round(usable * (bullish / (bullish + bearish)))));
    int bearishWidth = Math.max(2, Math.round(usable) - bullishWidth);
    if (bullishWidth + bearishWidth > Math.round(usable)) {
      bullishWidth = Math.max(2, Math.round(usable) - bearishWidth);
    }
    UiRoundedGlassPaintV1.fillArmor(
        context,
        UiRect.of(inner.x(), inner.y(), bullishWidth, inner.height()),
        bullishColor,
        0.88f,
        Math.max(1f, radius - inset));
    UiRoundedGlassPaintV1.fillArmor(
        context,
        UiRect.of(inner.x() + bullishWidth + dividerGap, inner.y(), bearishWidth, inner.height()),
        bearishColor,
        0.88f,
        Math.max(1f, radius - inset));
  }
}
