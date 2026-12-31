/*
 * 职责：为只读指标卡计算并绘制贴合右上轮廓的双层切面装饰。
 * 数据流：布局阶段由卡片尺寸生成几何与文字安全宽度；绘制阶段只读取已算好的矩形和当前主题 token。
 * 不变量：切面必须与卡片上缘和右缘相接，不生成悬空角块、细竖条或随机形状；窄卡与真实走势卡不绘制。
 * 边界：不读取业务数据，不参与命中测试，不改变卡片边界和文本内容。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 订单、账户与公司页指标卡共用的右上角结构切面。 */
final class MetricCornerFacetV1 {
  private static final float MIN_CARD_WIDTH = 210f;
  private static final float MIN_CARD_HEIGHT = 60f;
  private static final float MAX_WIDTH = 48f;
  private static final float MAX_HEIGHT = 34f;
  private static final float TEXT_GAP = 8f;
  private static final float OUTER_MIX = 0.14f;
  private static final float INNER_MIX = 0.30f;

  private final UiRect outerBounds;
  private final UiRect innerBounds;
  private final float outerCornerRadius;
  private final float outerCut;
  private final float innerCornerRadius;
  private final float innerCut;

  private MetricCornerFacetV1(
      UiRect outerBounds,
      UiRect innerBounds,
      float outerCornerRadius,
      float outerCut,
      float innerCornerRadius,
      float innerCut) {
    this.outerBounds = outerBounds;
    this.innerBounds = innerBounds;
    this.outerCornerRadius = outerCornerRadius;
    this.outerCut = outerCut;
    this.innerCornerRadius = innerCornerRadius;
    this.innerCut = innerCut;
  }

  static MetricCornerFacetV1 empty() {
    return new MetricCornerFacetV1(UiRect.EMPTY, UiRect.EMPTY, 0f, 0f, 0f, 0f);
  }

  /**
   * 按卡片实际边界生成切面几何。
   *
   * <p>外层贴住卡片上缘与右缘，外圆角按卡片圆角裁切；内层向内收 4px 并提高同色混入比例， 形成可辨认的折面而不引入描边亮线。宽度不足 210px 时直接禁用，优先保证标签与数值完整。
   */
  static MetricCornerFacetV1 layout(UiRect card, float cardRadius, boolean allowed) {
    if (!allowed
        || card == null
        || !card.isPositive()
        || card.width() < MIN_CARD_WIDTH
        || card.height() < MIN_CARD_HEIGHT) {
      return empty();
    }
    float width = Math.min(MAX_WIDTH, Math.max(38f, card.width() * 0.18f));
    float height = Math.min(MAX_HEIGHT, Math.max(26f, card.height() * 0.48f));
    // 卡片本体已采用交错装甲切角；切面右上角必须复用同一小切角公式，才能与卡片轮廓严丝合缝。
    float cornerCut =
        UiRoundedGlassPaintV1.armorSmallCut(UiRoundedGlassPaintV1.armorLargeCut(card, cardRadius));
    float clampedRadius = Math.max(0f, Math.min(cornerCut, Math.min(width, height) * 0.48f));
    float cut = Math.min(height * 0.44f, Math.min(width, height) * 0.48f);
    UiRect outer = UiRect.of(card.right() - width, card.y(), width, height);

    float innerWidth = width * 0.68f;
    float innerHeight = height * 0.62f;
    float inset = 4f;
    UiRect inner =
        UiRect.of(card.right() - inset - innerWidth, card.y() + inset, innerWidth, innerHeight);
    return new MetricCornerFacetV1(
        outer,
        inner,
        clampedRadius,
        cut,
        Math.max(0f, clampedRadius * 0.65f),
        Math.min(innerHeight * 0.44f, Math.min(innerWidth, innerHeight) * 0.48f));
  }

  boolean visible() {
    return outerBounds.isPositive() && innerBounds.isPositive();
  }

  float reservedWidth() {
    return visible() ? outerBounds.width() + TEXT_GAP : 0f;
  }

  /**
   * 使用卡片真实底色预合成不透明折面。
   *
   * <p>直接叠加半透明色会在浅色与深色主题产生不同浑浊度，因此这里以卡片填色为基底分别混入 指标色 14% 与 30%，再交给后端一次画实；语义色相来自调用方已解析的主题 token。
   */
  void paint(UiRenderContext context, UiTheme.Colors colors, int cardSurfaceArgb, int toneArgb) {
    if (!visible()) {
      return;
    }
    int outerFill = TradingWorkstationPaletteV1.mixRgb(cardSurfaceArgb, toneArgb, OUTER_MIX);
    int innerFill = TradingWorkstationPaletteV1.mixRgb(cardSurfaceArgb, toneArgb, INNER_MIX);
    UiRoundedGlassPaintV1.fillChamfered(
        context, outerBounds, 0f, outerCornerRadius, 0f, outerCut, outerFill, 1f);
    UiRoundedGlassPaintV1.fillChamfered(
        context, innerBounds, 0f, innerCornerRadius, 0f, innerCut, innerFill, 1f);
  }
}
