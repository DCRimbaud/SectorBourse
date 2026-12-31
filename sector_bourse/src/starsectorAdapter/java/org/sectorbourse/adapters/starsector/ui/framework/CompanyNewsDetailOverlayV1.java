/*
 * 职责：把一条公司新闻的完整标题、元信息、摘要和长正文放进可滚动 Modal 详情面板。
 * 数据流：卡片点击把稳定 rowId 交给宿主，宿主用同一不可变 NewsCardV1 构造本面板并挂入 UiRoot。
 * 不变量：唯一滚动 owner 是正文 ScrollView；关闭按钮与 ESC 都由 UiRoot 层栈恢复原来的卡片焦点。
 * 边界：不读取新闻档案、不重新生成文案、不执行公司或市场写入；高亮解析只复制已有子串颜色。
 * 失败语义：非法尺寸与空文本在构造期拒绝；缺失卡片时宿主不得打开空 Modal。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 公司新闻详情 Modal。 */
public final class CompanyNewsDetailOverlayV1 extends UiContainer {
  private static final int PADDING = 12;
  private static final int HEADER_HEIGHT = 36;
  private static final int CLOSE_WIDTH = 78;
  private static final int CLOSE_HEIGHT = 28;
  private static final int SECTION_GAP = 8;

  private final int width;
  private final int height;
  private final CompanyResearchContentV1.NewsCardV1 card;
  private final Text meta;
  private final Button closeButton;
  private final ScrollView scrollView;
  private final List<UiNode> focusTargets;

  /** 运行时和预览共用的详情面板宽度预算。 */
  public static int widthFor(float rootWidth) {
    return Math.round(
        Math.max(
            1f,
            Math.min(Math.max(1f, rootWidth), Math.min(780f, Math.max(520f, rootWidth - 96f)))));
  }

  /** 运行时和预览共用的详情面板高度预算。 */
  public static int heightFor(float rootHeight) {
    return Math.round(
        Math.max(
            1f,
            Math.min(Math.max(1f, rootHeight), Math.min(680f, Math.max(460f, rootHeight - 88f)))));
  }

  public CompanyNewsDetailOverlayV1(
      int width,
      int height,
      CompanyResearchContentV1.NewsCardV1 card,
      String closeLabel,
      Runnable closeAction) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("company news detail requires positive size");
    }
    this.width = width;
    this.height = height;
    this.card = Objects.requireNonNull(card, "card");
    String checkedClose = Objects.requireNonNull(closeLabel, "closeLabel").trim();
    if (checkedClose.isEmpty()) {
      throw new IllegalArgumentException("company news close label must not be blank");
    }
    Runnable close = Objects.requireNonNull(closeAction, "closeAction");
    UiTheme.Colors colors = UiTheme.defaults().colors();
    UiProductionDataChainV1.bindField(this, "company.research.content");

    Text category =
        new Text(
            UiStyle.of().fillWidth(true),
            card.category(),
            // Column 自动布局直接使用行高作为节点高度；字体键本身是 15px，行高必须
            // 覆盖字体的实际度量，否则分类胶囊会被裁掉上沿或下沿。
            UiTextStyle.singleLine("insignia15LTaa", 18).ellipsize(true),
            card.tone().argb(colors),
            1f);
    Text title =
        new Text(
            UiStyle.of().fillWidth(true),
            card.title(),
            UiTextStyle.singleLine("insignia15LTaa", 20).wrap(true, 3).ellipsize(false).lineGap(2),
            colors.text(),
            1f);
    List<UiTextHighlightV1> metaHighlights = new ArrayList<UiTextHighlightV1>();
    if (!card.bias().trim().isEmpty()) {
      metaHighlights.add(
          new UiTextHighlightV1(
              card.bias(),
              colors.readableText(card.tone().argb(colors), colors.surfaceAlternate())));
    }
    meta =
        new Text(
            UiStyle.of().fillWidth(true),
            card.date() + "  ·  " + card.market() + "  ·  " + card.bias(),
            UiTextStyle.singleLine("default13", 17).wrap(true, 2).ellipsize(false).lineGap(2),
            colors.mutedText(),
            1f,
            metaHighlights);
    List<UiTextHighlightV1> highlights =
        resolveHighlights(card.bodyHighlights(), colors, colors.surfaceAlternate());
    Text summary =
        new Text(
            UiStyle.of().fillWidth(true),
            card.summary(),
            UiTextStyle.singleLine("default12bold", 15).wrap(true, 8).ellipsize(false).lineGap(2),
            colors.text(),
            1f,
            highlights);
    String remainingBody = remainingAfterSummary(card.summary(), card.body());
    List<UiNode> articleChildren = new ArrayList<UiNode>();
    articleChildren.add(category);
    articleChildren.add(title);
    articleChildren.add(meta);
    articleChildren.add(summary);
    if (!remainingBody.isEmpty()) {
      articleChildren.add(
          new Text(
              UiStyle.of().fillWidth(true),
              remainingBody,
              UiTextStyle.singleLine("default15", 19)
                  .wrap(true, Integer.MAX_VALUE)
                  .ellipsize(false)
                  .lineGap(3),
              colors.mutedText(),
              1f,
              highlights));
    }
    Column article =
        new Column(
            UiStyle.of().fillWidth(true).padding(4).gap(12),
            articleChildren.toArray(new UiNode[0]));
    scrollView = new ScrollView(UiStyle.of().fillWidth(true).fillHeight(true).padding(4), article);
    closeButton =
        new Button(
            UiStyle.fixed(CLOSE_WIDTH, CLOSE_HEIGHT),
            checkedClose,
            UiTextStyle.singleLine("insignia15LTaa", 14)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 1)
                .ellipsize(false),
            colors.text(),
            ignored -> {
              close.run();
              return true;
            });
    UiProductionDataChainV1.bindControl(closeButton, "@company-news-detail-close");
    addChild(scrollView);
    addChild(closeButton);
    List<UiNode> targets = new ArrayList<UiNode>(2);
    targets.add(scrollView);
    targets.add(closeButton);
    focusTargets = Collections.unmodifiableList(targets);
  }

  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The modal owns its close button and registers it as an explicit focus target.")
  public Button closeButton() {
    return closeButton;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The modal owns the single article scroll viewport used by tests and focus.")
  public ScrollView scrollView() {
    return scrollView;
  }

  public String rowId() {
    return card.rowId();
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, height);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int x = Math.round(assignedBounds.x()) + PADDING;
    int y = Math.round(assignedBounds.y()) + PADDING;
    int w = Math.max(1, Math.round(assignedBounds.width()) - PADDING * 2);
    int h = Math.max(1, Math.round(assignedBounds.height()) - PADDING * 2);
    int bodyTop = y + HEADER_HEIGHT + SECTION_GAP;
    int bodyHeight = Math.max(0, y + h - bodyTop);
    UiLayoutPass.layoutChild(
        scrollView, bodyHeight > 0 ? UiRect.of(x, bodyTop, w, bodyHeight) : UiRect.EMPTY, context);
    UiLayoutPass.layoutChild(
        closeButton, UiRect.of(x + w - CLOSE_WIDTH, y + 1, CLOSE_WIDTH, CLOSE_HEIGHT), context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float radius = Math.max(10f, UiRoundedGlassPaintV1.modalRadius(context) - 4f);
    UiRoundedGlassPaintV1.fillPanel(context, bounds(), colors.surfaceAlternate(), 1f, radius);
    UiRoundedGlassPaintV1.outlinePanel(context, bounds(), colors.focus(), 0.84f, 1.2f, radius);
    UiRoundedGlassPaintV1.fill(
        context,
        UiRect.of(
            bounds().x() + PADDING,
            bounds().y() + PADDING + HEADER_HEIGHT + SECTION_GAP * 0.5f,
            Math.max(1f, bounds().width() - PADDING * 2f),
            1f),
        colors.border(),
        0.28f,
        1f);
    super.paint(context);
  }

  private static List<UiTextHighlightV1> resolveHighlights(
      List<CompanyResearchContentV1.NewsHighlightV1> source,
      UiTheme.Colors colors,
      int backgroundArgb) {
    List<UiTextHighlightV1> resolved = new ArrayList<UiTextHighlightV1>();
    for (CompanyResearchContentV1.NewsHighlightV1 highlight : source) {
      int preferred =
          highlight.colorArgb() != 0 ? highlight.colorArgb() : highlight.tone().argb(colors);
      int color = colors.readableText(preferred, backgroundArgb);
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
    return Collections.unmodifiableList(resolved);
  }

  /**
   * 正文若已经以摘要段开头，详情页只保留一次该段。
   *
   * <p>摘要由首段派生是生产默认行为；直接同时绘制摘要和完整正文会让同一句话连续出现两次。 这里只删除与摘要完全一致的前缀，不截断或改写其余事实文本。
   */
  private static String remainingAfterSummary(String summary, String body) {
    String checkedSummary = summary == null ? "" : summary.trim();
    String checkedBody = body == null ? "" : body.trim();
    if (!checkedSummary.isEmpty() && checkedBody.startsWith(checkedSummary)) {
      return checkedBody.substring(checkedSummary.length()).trim();
    }
    return checkedBody;
  }
}
