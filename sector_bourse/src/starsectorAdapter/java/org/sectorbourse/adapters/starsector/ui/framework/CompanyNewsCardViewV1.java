/*
 * 职责：把一条公司新闻卡片的分类、标题、摘要、日期和方向读数排成可点击的紧凑卡片。
 * 数据流：不可变 NewsCardV1 保存完整正文与摘要；卡片只展示摘要，点击动作交给宿主打开详情 Modal。
 * 不变量：列表卡片不截断底层正文数据；所有高亮只按精确子串映射颜色，不改变可见文本。
 * 边界：不读取新闻档案、不重新选择模板、不计算市场方向；预览与生产共用同一个 retained 节点。
 * 失败语义：空卡片或非正尺寸在构造期拒绝；动作缺失时仍保留只读卡片，不伪造业务跳转。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 公司新闻列表和概览页共用的只读卡片。 */
final class CompanyNewsCardViewV1 extends UiContainer {
  static final int FULL_HEIGHT = 118;
  static final int COMPACT_HEIGHT = 82;
  private static final int PADDING = 10;
  private static final int RADIUS = 8;

  private final CompanyResearchContentV1.NewsCardV1 card;
  private final boolean compact;
  private final int height;
  private final UiPillV1 categoryPill;
  private final Text title;
  private final Text summary;
  private final Text date;
  private final Text bias;
  private final Text footer;
  private final Text openHint;
  private final Button action;

  CompanyNewsCardViewV1(CompanyResearchContentV1.NewsCardV1 card) {
    this(card, false);
  }

  CompanyNewsCardViewV1(CompanyResearchContentV1.NewsCardV1 card, boolean compact) {
    super(UiStyle.of().fillWidth(true).height(compact ? COMPACT_HEIGHT : FULL_HEIGHT));
    this.card = Objects.requireNonNull(card, "card");
    this.compact = compact;
    height = compact ? COMPACT_HEIGHT : FULL_HEIGHT;
    UiTheme.Colors colors = UiTheme.defaults().colors();
    categoryPill =
        new UiPillV1(
            card.category(),
            categoryTone(card.categoryKind()).argb(colors),
            false,
            UiPillV1.DEFAULT_HEIGHT);
    UiTextStyle titleStyle =
        UiTextStyle.singleLine("insignia15LTaa", compact ? 14 : 16)
            .wrap(true, compact ? 1 : 2)
            .ellipsize(true)
            .lineGap(1);
    title = new Text(UiStyle.of().fillWidth(true), card.title(), titleStyle, colors.text(), 1f);
    UiTextStyle summaryStyle =
        UiTextStyle.singleLine(compact ? "default12" : "default13", compact ? 15 : 16)
            .wrap(true, compact ? 1 : 2)
            .ellipsize(true)
            .lineGap(1);
    List<UiTextHighlightV1> highlights = resolveHighlights(card.bodyHighlights(), colors);
    summary =
        new Text(
            UiStyle.of().fillWidth(true),
            card.summary(),
            summaryStyle,
            colors.mutedText(),
            1f,
            highlights);
    date =
        new Text(
            UiStyle.of().fillHeight(true),
            card.date(),
            UiTextStyle.singleLine("default11", 14)
                .alignment(UiTextAlignment.RIGHT)
                .ellipsize(true),
            colors.mutedText(),
            1f);
    bias =
        new Text(
            UiStyle.of().fillHeight(true),
            card.bias(),
            UiTextStyle.singleLine("default12bold", 14)
                .alignment(UiTextAlignment.RIGHT)
                .wrap(true, 2)
                .lineGap(1)
                .ellipsize(true),
            card.tone().argb(colors),
            1f);
    footer =
        new Text(
            UiStyle.of().fillHeight(true),
            card.market(),
            UiTextStyle.singleLine("default11", 14)
                .alignment(UiTextAlignment.RIGHT)
                .ellipsize(true),
            colors.mutedText(),
            0.92f);
    // 明确的右向提示把“点开完整新闻”与普通静态信息卡区分开；不使用仅靠悬停才出现的
    // 隐式 affordance，因为手柄、键盘和触控板用户都看不到悬停。
    openHint =
        new Text(
            UiStyle.of().fillHeight(true),
            ">",
            UiTextStyle.singleLine("insignia15LTaa", 17)
                .alignment(UiTextAlignment.RIGHT)
                .ellipsize(true),
            colors.focus(),
            1f);
    action =
        new Button(
            UiStyle.of().fillWidth(true).fillHeight(true),
            "",
            UiTextStyle.singleLine("default12", 15),
            colors.text(),
            ignored -> {
              card.openAction().run();
              return true;
            },
            false);
    UiProductionDataChainV1.bindControl(action, "@company-news-open");
    addChild(categoryPill);
    addChild(title);
    addChild(summary);
    addChild(date);
    addChild(bias);
    if (!compact) {
      addChild(footer);
      addChild(openHint);
    }
    addChild(action);
  }

  Button actionButton() {
    return action;
  }

  String rowId() {
    return card.rowId();
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    int preferred =
        widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED ? 720 : Math.max(1, widthSpec.size());
    return UiSizing.resolve(style(), widthSpec, heightSpec, preferred, height);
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
    int pillWidth =
        Math.max(
            72,
            Math.min(
                108,
                categoryPill
                    .measure(
                        MeasureSpec.unspecified(),
                        MeasureSpec.exactly(UiPillV1.DEFAULT_HEIGHT),
                        context)
                    .width()));
    // 生产卡片日期是完整游戏日期（206-03-26），不能按预览短格式 03-26 定宽；
    // 以真实文本测量夹紧，既避免证据门禁报截断，也给英文月份格式留出稳定增量。
    int dateWidth =
        Math.min(
            112, Math.max(84, (int) Math.ceil(context.textWidth(card.date(), "default") + 8f)));
    int rightMetaWidth = Math.min(compact ? 98 : 138, Math.max(78, w / 4));
    int contentX = x + pillWidth + 8;
    int contentWidth = Math.max(1, w - pillWidth - 8);

    UiLayoutPass.layoutChild(
        categoryPill, UiRect.of(x, y, pillWidth, UiPillV1.DEFAULT_HEIGHT), context);
    UiLayoutPass.layoutChild(
        title,
        UiRect.of(contentX, y - 1, Math.max(1, w - pillWidth - dateWidth - 16), compact ? 20 : 38),
        context);
    UiLayoutPass.layoutChild(date, UiRect.of(x + w - dateWidth, y + 1, dateWidth, 18), context);

    int summaryY = y + (compact ? 25 : 40);
    int summaryRight = Math.max(88, rightMetaWidth + 8);
    int summaryWidth = Math.max(120, w - pillWidth - summaryRight - 10);
    UiLayoutPass.layoutChild(
        summary,
        UiRect.of(
            contentX,
            summaryY,
            Math.min(summaryWidth, Math.max(1, contentWidth - dateWidth - 6)),
            compact ? 18 : 38),
        context);
    UiLayoutPass.layoutChild(
        bias,
        UiRect.of(x + w - rightMetaWidth, summaryY, rightMetaWidth, compact ? 30 : 38),
        context);
    if (!compact) {
      UiLayoutPass.layoutChild(
          footer,
          UiRect.of(
              x + w - Math.min(190, rightMetaWidth + 40),
              y + h - 18,
              Math.min(162, rightMetaWidth + 12),
              18),
          context);
    }
    UiLayoutPass.layoutChild(
        openHint, compact ? UiRect.EMPTY : UiRect.of(x + w - 12, y + h - 18, 10, 18), context);
    UiLayoutPass.layoutChild(action, assignedBounds, context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    // 使用极轻的语义表面染色代替旧左侧竖条：卡片身份由分类胶囊和文字承担，
    // 反复排列时不会出现一排抢占注意力的细线。
    int cardSurface =
        TradingWorkstationPaletteV1.mixRgb(
            colors.surface(), card.tone().argb(colors), compact ? 0.028f : 0.042f);
    // 卡片外圈、倒角和语义轻染面层一次完成，选中/悬停不会再叠第二道细框。
    UiRoundedGlassPaintV1.fillPanel(context, bounds(), cardSurface, 1f, RADIUS);
    super.paint(context);
  }

  private static CompanyResearchContentV1.ToneV1 categoryTone(
      CompanyResearchContentV1.NewsCategoryV1 kind) {
    switch (kind) {
      case RISK:
        return CompanyResearchContentV1.ToneV1.WARNING;
      case OPERATIONS:
      case MARKET:
      case REPORT:
        return CompanyResearchContentV1.ToneV1.INFO;
      case CORPORATE:
      case ALL:
      default:
        return CompanyResearchContentV1.ToneV1.FOCUS;
    }
  }

  /**
   * 把正文里的精确高亮复制到卡片摘要，并按卡片真实底板重新校正对比度。
   *
   * <p>新闻摘要并非独立摘要字段，而是正文首段；若摘要不应用高亮，列表页会看起来全是 灰字。这里只映射已存在子串，不改变文字，也不接受绘制期临时生成的新颜色。
   */
  private static List<UiTextHighlightV1> resolveHighlights(
      List<CompanyResearchContentV1.NewsHighlightV1> source, UiTheme.Colors colors) {
    List<UiTextHighlightV1> resolved = new ArrayList<UiTextHighlightV1>();
    for (CompanyResearchContentV1.NewsHighlightV1 highlight : source) {
      int preferred =
          highlight.colorArgb() != 0 ? highlight.colorArgb() : highlight.tone().argb(colors);
      int readable = colors.readableText(preferred, colors.surface());
      UiTextHighlightV1 candidate = new UiTextHighlightV1(highlight.text(), readable);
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
}
