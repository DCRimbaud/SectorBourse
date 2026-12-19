/*
 * 职责：在 retained 节点中绘制中心品牌标题、圆角玻璃高光和入场进度轨迹。
 * 输入/输出：父级视口决定边界，EntryTitleCrossfadeV1 提供标题 alpha 与进度。
 * 不变量：绘制不改变布局、命中区或文本测量；alpha 为 0 时不提交任何绘制命令。
 * 边界：只依赖共享 UiRenderContext 和主题 token，不读取游戏或业务状态。
 * 失败语义：品牌纹理不可用时回退为居中文案，不抛出资源异常。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** 入场交叉过渡的中心 retained 覆盖节点。 */
public final class EntryTitleOverlayV1 extends UiNode {
  /** 品牌标题资源路径；运行时与 Java2D 预览使用同一键。 */
  public static final String WORDMARK_RESOURCE =
      "graphics/sector_bourse/ui/brand/sector_bourse_wordmark.png";

  private static final String UI_FONT = "insignia15LTaa";
  private static final String SMALL_FONT = "graphics/fonts/small_fonts8.fnt";
  private static final float ALPHA_EPSILON = 0.001f;

  private final EntryTitleCrossfadeV1 motion;

  /** 创建覆盖整个宿主视口的入场节点。 */
  public EntryTitleOverlayV1(EntryTitleCrossfadeV1 motion) {
    super(UiStyle.of().fillWidth(true).fillHeight(true));
    this.motion = Objects.requireNonNull(motion, "motion");
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(
        style(),
        widthSpec,
        heightSpec,
        Math.round(TradingWorkstationLayoutV1.BASE_WIDTH),
        Math.round(TradingWorkstationLayoutV1.BASE_HEIGHT));
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    float alpha = motion.titleAlpha();
    if (alpha <= ALPHA_EPSILON || !bounds().isPositive()) {
      return;
    }
    float progress = motion.progress();
    UiTheme theme = context.theme();
    int background = theme.colors().background();
    int surface = theme.colors().surfaceAlternate();
    int text = theme.colors().text();
    int muted = theme.colors().mutedText();
    int accent = theme.colors().focus();
    int info = theme.colors().info();
    int warm = theme.colors().warning();
    float radius = UiRoundedGlassPaintV1.modalRadius(context);

    float hostWidth = bounds().width();
    float hostHeight = bounds().height();
    float centerX = hostWidth * 0.5f;
    float centerY = hostHeight * 0.5f;
    float bandWidth = Math.max(1f, Math.min(hostWidth - 72f, 1080f));
    float bandHeight = Math.max(1f, Math.min(hostHeight - 72f, 236f));
    float left = centerX - bandWidth * 0.5f;
    float top = centerY - bandHeight * 0.5f;
    float bottom = top + bandHeight;

    drawVeilStrips(context, left, top, bandWidth, bandHeight, background, alpha);
    UiRect panel =
        UiRect.of(
            left + 10f, top + 10f, Math.max(1f, bandWidth - 20f), Math.max(1f, bandHeight - 20f));
    UiRoundedGlassPaintV1.fillPanel(
        context, panel, surface, 0.48f * alpha, Math.max(1f, radius - 2f));
    UiRoundedGlassPaintV1.outlinePanel(
        context, panel, theme.colors().border(), 0.40f * alpha, 1f, Math.max(1f, radius - 2f));
    UiRoundedGlassPaintV1.paintGlassAccents(
        context, panel, accent, info, warm, 0.88f * alpha, Math.max(1f, radius - 2f));
    drawRegistrationTicks(
        context, panel.x() + 4f, panel.right() - 4f, panel.y(), panel.bottom(), muted, alpha);

    float wordmarkWidth = Math.max(1f, Math.min(bandWidth - 128f, 640f));
    float wordmarkHeight = Math.max(1f, wordmarkWidth * 135f / 768f);
    float wordmarkX = centerX - wordmarkWidth * 0.5f;
    float wordmarkY = centerY - wordmarkHeight * 0.5f - 13f;
    UiRect wordmarkBounds = UiRect.of(wordmarkX, wordmarkY, wordmarkWidth, wordmarkHeight);
    boolean wordmarkDrawn =
        context.drawSpriteIfAvailable(
            WORDMARK_RESOURCE, wordmarkBounds, 0xffffffff, alpha, UiTexture.FitMode.FIT);
    if (!wordmarkDrawn) {
      context.drawText(
          "SECTOR BOURSE",
          UiRect.of(left + 24f, wordmarkY + wordmarkHeight * 0.35f, bandWidth - 48f, 34f),
          UI_FONT,
          text,
          alpha,
          UiTextAlignment.CENTER);
    }

    float captionY = wordmarkY + wordmarkHeight + 7f;
    context.drawText(
        "STOCK EXCHANGE TERMINAL",
        UiRect.of(left + 24f, captionY, bandWidth - 48f, 14f),
        SMALL_FONT,
        muted,
        0.88f * alpha,
        UiTextAlignment.CENTER);
    drawProgressTrace(context, centerX, bottom - 25f, progress, accent, info, alpha);
  }

  private static void drawVeilStrips(
      UiRenderContext context,
      float left,
      float top,
      float width,
      float height,
      int background,
      float alpha) {
    int strips = 8;
    float stripHeight = height / strips;
    for (int index = 0; index < strips; index++) {
      float ratio = index / (float) (strips - 1);
      float weight = 0.32f + 0.22f * (1f - Math.abs(ratio - 0.5f) * 2f);
      context.fill(
          UiRect.of(left, top + stripHeight * index, width, stripHeight + 0.5f),
          background,
          weight * alpha);
    }
  }

  private static void drawRegistrationTicks(
      UiRenderContext context,
      float left,
      float right,
      float top,
      float bottom,
      int muted,
      float alpha) {
    float y = (top + bottom) * 0.5f;
    context.fill(UiRect.of(left + 9f, y - 18f, 3f, 1f), muted, 0.46f * alpha);
    context.fill(UiRect.of(left + 9f, y + 17f, 3f, 1f), muted, 0.46f * alpha);
    context.fill(UiRect.of(right - 12f, y - 18f, 3f, 1f), muted, 0.46f * alpha);
    context.fill(UiRect.of(right - 12f, y + 17f, 3f, 1f), muted, 0.46f * alpha);
  }

  private static void drawProgressTrace(
      UiRenderContext context,
      float centerX,
      float y,
      float progress,
      int accent,
      int info,
      float alpha) {
    float trackWidth = 220f;
    float left = centerX - trackWidth * 0.5f;
    UiRoundedGlassPaintV1.fill(
        context, UiRect.of(left, y, trackWidth, 2f), info, 0.26f * alpha, 1f);
    UiRoundedGlassPaintV1.fill(
        context, UiRect.of(left, y, trackWidth * progress, 2f), accent, 0.86f * alpha, 1f);
    float markerX = left + trackWidth * progress;
    float markerY = y + 1f;
    UiRoundedGlassPaintV1.fillCircle(context, markerX, markerY, 2.8f, accent, 0.92f * alpha);
    UiRoundedGlassPaintV1.outlineCircle(context, markerX, markerY, 4.6f, accent, 0.54f * alpha, 1f);
  }
}
