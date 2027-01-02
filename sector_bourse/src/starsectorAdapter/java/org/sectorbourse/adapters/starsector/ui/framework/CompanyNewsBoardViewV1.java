/*
 * 职责：呈现公司资讯页的分类筛选、完整卡片列表、空状态和唯一纵向滚动视口。
 * 数据流：NewsBoardBlockV1 提供已筛选卡片和真实筛选动作；本视图只创建一次按钮与卡片 retained 节点。
 * 不变量：所有新闻卡片共用同一滚动 owner；卡片点击动作与筛选动作均可由根焦点路由触达。
 * 边界：不读取业务状态、不执行新闻筛选、不构造详情文案；筛选后的重建由 Presenter/宿主负责。
 * 失败语义：非法尺寸或空筛选由内容模型拒绝；空卡片显示显式空状态而不是伪造示例新闻。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 公司资讯页的共享 retained 主视图。 */
public final class CompanyNewsBoardViewV1 extends UiContainer {
  private static final int RADIUS = 10;
  private static final int HEADER_HEIGHT = 46;
  private static final int CARD_GAP = 8;

  private final int width;
  private final int height;
  private final CompanyResearchContentV1.NewsBoardBlockV1 content;
  private final Text title;
  private final List<Button> filterButtons;
  private final UiPillV1 periodPill;
  private final ScrollView scrollView;
  private final Text emptyText;
  private final List<CompanyNewsCardViewV1> cards;
  private final List<UiNode> focusTargets;

  public CompanyNewsBoardViewV1(
      int width, int height, CompanyResearchContentV1.NewsBoardBlockV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("company news board requires positive size");
    }
    this.width = width;
    this.height = height;
    this.content = Objects.requireNonNull(content, "content");
    UiProductionDataChainV1.bindField(this, "company.research.content");
    UiTheme.Colors colors = UiTheme.defaults().colors();
    title =
        new Text(
            UiStyle.of().fillHeight(true),
            content.title(),
            UiTextStyle.singleLine("insignia15LTaa", 16).ellipsize(true),
            colors.text(),
            1f);
    List<Button> createdFilters = new ArrayList<Button>(content.filters().size());
    for (CompanyResearchContentV1.NewsFilterV1 filter : content.filters()) {
      Button button =
          new Button(
              UiStyle.of().fillHeight(true).padding(4),
              filter.label(),
              UiTextStyle.singleLine("insignia15LTaa", 13)
                  .alignment(UiTextAlignment.CENTER)
                  .wrap(true, 1)
                  .ellipsize(true),
              filter.selected() ? colors.text() : colors.mutedText(),
              ignored -> {
                filter.activation().run();
                return true;
              });
      button.setGrouped(true);
      button.setSelected(filter.selected());
      button.setEnabled(filter.enabled());
      UiProductionDataChainV1.bindControl(button, "@company-news-filter");
      createdFilters.add(button);
    }
    filterButtons = Collections.unmodifiableList(createdFilters);
    periodPill =
        new UiPillV1(
            content.periodLabel().isEmpty() ? "-" : content.periodLabel(),
            colors.mutedText(),
            false,
            UiPillV1.DEFAULT_HEIGHT);

    List<CompanyNewsCardViewV1> createdCards =
        new ArrayList<CompanyNewsCardViewV1>(content.cards().size());
    if (content.cards().isEmpty()) {
      emptyText =
          new Text(
              UiStyle.of().fillWidth(true),
              content.emptyMessage(),
              UiTextStyle.singleLine("default14", 18).wrap(true, 3).ellipsize(false),
              colors.mutedText(),
              1f);
      scrollView = null;
    } else {
      emptyText = null;
      List<UiNode> cardNodes = new ArrayList<UiNode>(content.cards().size());
      for (CompanyResearchContentV1.NewsCardV1 card : content.cards()) {
        CompanyNewsCardViewV1 node = new CompanyNewsCardViewV1(card, false);
        createdCards.add(node);
        cardNodes.add(node);
      }
      Column list =
          new Column(UiStyle.of().fillWidth(true).gap(CARD_GAP), cardNodes.toArray(new UiNode[0]));
      scrollView = new ScrollView(UiStyle.of().fillWidth(true).fillHeight(true).padding(2), list);
    }
    cards = Collections.unmodifiableList(createdCards);
    addChild(title);
    for (Button button : filterButtons) {
      addChild(button);
    }
    if (!content.periodLabel().isEmpty()) {
      addChild(periodPill);
    }
    if (scrollView != null) {
      addChild(scrollView);
    } else {
      addChild(emptyText);
    }
    List<UiNode> targets = new ArrayList<UiNode>();
    for (Button button : filterButtons) {
      targets.add(button);
    }
    if (scrollView != null) {
      targets.add(scrollView);
      for (CompanyNewsCardViewV1 card : cards) {
        targets.add(card.actionButton());
      }
    }
    focusTargets = Collections.unmodifiableList(targets);
  }

  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  public Button filterButton(int index) {
    if (index < 0 || index >= filterButtons.size()) {
      throw new IllegalArgumentException("unknown company news filter: " + index);
    }
    return filterButtons.get(index);
  }

  public Button cardActionButton(int index) {
    if (index < 0 || index >= cards.size()) {
      throw new IllegalArgumentException("unknown company news card: " + index);
    }
    return cards.get(index).actionButton();
  }

  /** 按稳定新闻行号查找当前可见卡片的点击控件，供宿主在 Modal 关闭后恢复焦点。 */
  Button actionButtonForRow(String rowId) {
    if (rowId == null || rowId.trim().isEmpty()) {
      return null;
    }
    String checked = rowId.trim();
    for (CompanyNewsCardViewV1 card : cards) {
      if (checked.equals(card.rowId())) {
        return card.actionButton();
      }
    }
    return null;
  }

  public int cardCount() {
    return cards.size();
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The board owns the single card list scroll viewport used by tests and focus.")
  public ScrollView scrollView() {
    return scrollView;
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
    int x = Math.round(assignedBounds.x()) + 12;
    int y = Math.round(assignedBounds.y()) + 8;
    int w = Math.max(1, Math.round(assignedBounds.width()) - 24);
    int periodWidth =
        content.periodLabel().isEmpty()
            ? 0
            : Math.min(
                86,
                Math.max(
                    54,
                    periodPill
                        .measure(
                            MeasureSpec.unspecified(),
                            MeasureSpec.exactly(UiPillV1.DEFAULT_HEIGHT),
                            context)
                        .width()));
    int titleWidth = Math.min(124, Math.max(88, w / 6));
    UiLayoutPass.layoutChild(title, UiRect.of(x, y + 5, titleWidth, 28), context);
    int filterLeft = x + titleWidth + 10;
    int filterRight = x + w - (periodWidth > 0 ? periodWidth + 10 : 0);
    int filterSpace = Math.max(1, filterRight - filterLeft);
    int gap = 3;
    int filterWidth =
        Math.max(
            44, (filterSpace - gap * Math.max(0, filterButtons.size() - 1)) / filterButtons.size());
    for (int index = 0; index < filterButtons.size(); index++) {
      UiLayoutPass.layoutChild(
          filterButtons.get(index),
          UiRect.of(filterLeft + index * (filterWidth + gap), y + 8, filterWidth, 28),
          context);
    }
    if (periodWidth > 0) {
      UiLayoutPass.layoutChild(
          periodPill,
          UiRect.of(x + w - periodWidth, y + 8, periodWidth, UiPillV1.DEFAULT_HEIGHT),
          context);
    }
    int bodyY = y + HEADER_HEIGHT;
    int bodyHeight = Math.max(0, Math.round(assignedBounds.bottom()) - 8 - bodyY);
    if (scrollView != null) {
      UiLayoutPass.layoutChild(
          scrollView, bodyHeight > 0 ? UiRect.of(x, bodyY, w, bodyHeight) : UiRect.EMPTY, context);
    } else {
      UiLayoutPass.layoutChild(
          emptyText,
          bodyHeight > 0
              ? UiRect.of(x + 12, bodyY + 12, Math.max(1, w - 24), Math.min(80, bodyHeight - 12))
              : UiRect.EMPTY,
          context);
    }
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    // 新闻主板使用三层实心装甲板；分隔标题与正文的 1px 线只承担阅读分组，不作为外框重复描边。
    UiRoundedGlassPaintV1.fillPanel(context, bounds(), colors.surface(), 1f, RADIUS);
    context.fill(
        UiRect.of(
            bounds().x() + 12f,
            bounds().y() + HEADER_HEIGHT + 2f,
            Math.max(1f, bounds().width() - 24f),
            1f),
        colors.border(),
        0.22f);
    super.paint(context);
  }
}
