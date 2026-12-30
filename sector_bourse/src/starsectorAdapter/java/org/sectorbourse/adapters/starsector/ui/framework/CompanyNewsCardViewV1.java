/*
 * 职责：以只读卡片呈现一条已本地化的公司新闻标题、正文、市场与方向信息。
 * 输入/输出：不可变 `NewsCardV1` 输出带语义边条、圆角底板和自动换行正文的 retained 节点。
 * 边界：不解析本地化、不构造业务文本、不修改新闻分页或市场状态。
 * 不变量：卡片高度由真实换行结果决定；正文不会被截成固定行数；颜色全部来自活动界面主题。
 * 失败语义：空行标识或空文本在 DTO 构造期拒绝；绘制阶段遇到零尺寸仅跳过底板。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 公司新闻流中的单张只读信息卡片。 */
final class CompanyNewsCardViewV1 extends UiContainer {
  private static final int CARD_RADIUS = 10;
  private static final int ACCENT_WIDTH = 4;
  private static final int CONTENT_INSET = 4;

  private final CompanyResearchContentV1.NewsCardV1 card;
  private final Column content;

  /**
   * 创建卡片及内部文本列。
   *
   * <p>标题和正文的本地化已在调用方完成；这里只做展示排版。卡片外沿与左侧语义条由本节点绘制， 文本列保持独立 retained 子树，滚动时复用同一批文本布局，不在每帧重新拼接或测量字符串。
   */
  CompanyNewsCardViewV1(CompanyResearchContentV1.NewsCardV1 card) {
    super(UiStyle.of().fillWidth(true));
    this.card = Objects.requireNonNull(card, "card");
    UiTheme.Colors colors = UiTheme.defaults().colors();
    // 高亮只保存“精确子串 → 颜色”映射，不拆分或改写原文本；绘制层在每行内命中，
    // 因此换行、复制和语言切换后的正文内容保持不变，未命中的关键词也不会报错。
    List<UiTextHighlightV1> highlights = resolveHighlights(card.bodyHighlights(), colors);
    Text meta =
        new Text(
            UiStyle.of().fillWidth(true),
            card.category() + "  ·  " + card.date(),
            UiTextStyle.singleLine("insignia15LTaa", 13).wrap(true, 2).ellipsize(false),
            card.tone().argb(colors),
            0.94f);
    Text title =
        new Text(
            UiStyle.of().fillWidth(true),
            card.title(),
            UiTextStyle.singleLine("insignia15LTaa", 18).wrap(true, 4).ellipsize(false).lineGap(1),
            colors.text(),
            1f,
            highlights);
    Text body =
        new Text(
            UiStyle.of().fillWidth(true),
            card.body(),
            UiTextStyle.singleLine("default", 15)
                .wrap(true, Integer.MAX_VALUE)
                .ellipsize(false)
                .lineGap(2),
            colors.mutedText(),
            1f,
            highlights);
    Text footer =
        new Text(
            UiStyle.of().fillWidth(true),
            card.market() + "  ·  " + card.bias(),
            UiTextStyle.singleLine("default", 13).wrap(true, 2).ellipsize(false),
            card.tone().argb(colors),
            0.96f);
    content =
        new Column(UiStyle.of().fillWidth(true).padding(14).gap(7), meta, title, body, footer);
    addChild(content);
  }

  /** 将语义/显式高亮转换为绘制层色值；重复子串只保留先登记的语义，避免整段重复查找。 */
  private static List<UiTextHighlightV1> resolveHighlights(
      List<CompanyResearchContentV1.NewsHighlightV1> source, UiTheme.Colors colors) {
    List<UiTextHighlightV1> resolved = new ArrayList<UiTextHighlightV1>();
    for (CompanyResearchContentV1.NewsHighlightV1 highlight : source) {
      int color =
          highlight.colorArgb() != 0 ? highlight.colorArgb() : highlight.tone().argb(colors);
      UiTextHighlightV1 candidate = new UiTextHighlightV1(highlight.text(), color);
      boolean duplicate = false;
      for (UiTextHighlightV1 existing : resolved) {
        if (existing.text().equals(candidate.text())) {
          duplicate = true;
          break;
        }
      }
      if (!duplicate) {
        resolved.add(candidate);
      }
    }
    return resolved;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    int width =
        widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED ? 720 : Math.max(1, widthSpec.size());
    int contentWidth = Math.max(1, width - ACCENT_WIDTH - CONTENT_INSET);
    MeasureResult child = content.measure(MeasureSpec.exactly(contentWidth), heightSpec, context);
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, child.height());
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    float contentX = assignedBounds.x() + ACCENT_WIDTH + CONTENT_INSET;
    float contentWidth = Math.max(1f, assignedBounds.width() - ACCENT_WIDTH - CONTENT_INSET);
    UiLayoutPass.layoutChild(
        content,
        UiRect.of(contentX, assignedBounds.y(), contentWidth, assignedBounds.height()),
        context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    UiTheme.Colors colors = context.theme().colors();
    if (bounds().isPositive()) {
      UiRoundedGlassPaintV1.fill(context, bounds(), colors.surfaceAlternate(), 0.78f, CARD_RADIUS);
      UiRoundedGlassPaintV1.outline(context, bounds(), colors.border(), 0.34f, 1f, CARD_RADIUS);
      float accentHeight = Math.max(0f, bounds().height() - 16f);
      if (accentHeight > 0f) {
        context.fillRounded(
            UiRect.of(bounds().x() + 1f, bounds().y() + 8f, ACCENT_WIDTH, accentHeight),
            ACCENT_WIDTH * 0.5f,
            card.tone().argb(colors),
            0.96f);
      }
    }
    super.paint(context);
  }
}
