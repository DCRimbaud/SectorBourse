/*
 * 职责：把声明式卡片网格排成响应式 retained 组件，并提供真实点击、禁用、选择与焦点行为。
 * 输入/输出：视口宽度和 UiCardGridViewContentV1 输出单列或双列白色卡片；点击只调用卡片回调。
 * 不变量：卡片不越出自身边界；同一时刻只有传入的 selected 状态高亮；空集不伪造数据卡片。
 * 边界：不读取订单或公司业务、不计算进度、不创建 ScrollView；外层滚动区继续是唯一滚动 owner。
 * 失败语义：非法尺寸和内容在构造期拒绝；禁用卡片的指针与键盘都不触发动作。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 订单与摘要页面共用的高密度卡片网格。 */
public final class CardGridViewV1 extends UiContainer {
  private static final int CARD_HEIGHT = 116;
  private static final int GAP = 8;
  private static final int TITLE_HEIGHT = 22;
  private static final int MIN_COLUMN_WIDTH = 300;

  private final int preferredWidth;
  private final UiCardGridViewContentV1 content;
  private final Text titleText;
  private final Text emptyText;
  private final List<CardNodeV1> cardNodes;
  private final List<Button> buttons;
  private final int desiredHeight;

  /** 使用显式参考宽度构建网格；最终列数由布局时真实宽度再次判定。 */
  public CardGridViewV1(int preferredWidth, UiCardGridViewContentV1 content) {
    super(UiStyle.of().fillWidth(true));
    if (preferredWidth <= 0) {
      throw new IllegalArgumentException("card grid reference width must be positive");
    }
    this.preferredWidth = preferredWidth;
    this.content = Objects.requireNonNull(content, "content");
    UiTheme.Colors colors = UiTheme.defaults().colors();
    titleText =
        new Text(
            UiStyle.of().fillWidth(true),
            content.title(),
            UiTextStyle.singleLine("insignia15LTaa", 17).wrap(true, 2).ellipsize(false),
            colors.mutedText(),
            1f);
    emptyText =
        new Text(
            UiStyle.of().fillWidth(true),
            "",
            UiTextStyle.singleLine("default", 14).wrap(true, 4).ellipsize(false),
            colors.mutedText(),
            1f);
    List<CardNodeV1> created = new ArrayList<CardNodeV1>(content.cards().size());
    List<Button> createdButtons = new ArrayList<Button>(content.cards().size());
    for (UiCardGridViewContentV1.CardV1 card : content.cards()) {
      CardNodeV1 node = new CardNodeV1(card, content.controlId());
      created.add(node);
      createdButtons.add(node.overlayButton());
      addChild(node);
    }
    cardNodes = Collections.unmodifiableList(created);
    buttons = Collections.unmodifiableList(createdButtons);
    if (!content.title().isEmpty()) {
      addChild(titleText);
    }
    int rows = rowCount(preferredWidth, content.preferredColumns(), content.cards().size());
    desiredHeight =
        (content.title().isEmpty() ? 0 : TITLE_HEIGHT + 6)
            + Math.max(1, rows) * CARD_HEIGHT
            + Math.max(0, Math.max(1, rows) - 1) * GAP;
  }

  public List<Button> buttons() {
    return buttons;
  }

  public List<CardNodeV1> cards() {
    return cardNodes;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, preferredWidth, desiredHeight);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int width = Math.max(1, Math.round(assignedBounds.width()));
    int yOffset = 0;
    if (!content.title().isEmpty()) {
      UiLayoutPass.layoutChild(
          titleText,
          UiRect.of(assignedBounds.x(), assignedBounds.y(), width, TITLE_HEIGHT),
          context);
      yOffset = TITLE_HEIGHT + 6;
    }
    if (cardNodes.isEmpty()) {
      UiLayoutPass.layoutChild(
          emptyText,
          UiRect.of(assignedBounds.x(), assignedBounds.y() + yOffset, width, CARD_HEIGHT),
          context);
      return;
    }
    int columns = columnCount(width, content.preferredColumns(), cardNodes.size());
    int cardWidth = Math.max(1, (width - GAP * (columns - 1)) / columns);
    for (int index = 0; index < cardNodes.size(); index++) {
      int column = index % columns;
      int row = index / columns;
      int x = Math.round(assignedBounds.x()) + column * (cardWidth + GAP);
      int y = Math.round(assignedBounds.y()) + yOffset + row * (CARD_HEIGHT + GAP);
      UiLayoutPass.layoutChild(
          cardNodes.get(index), UiRect.of(x, y, cardWidth, CARD_HEIGHT), context);
    }
  }

  private static int rowCount(int width, int preferredColumns, int cardCount) {
    if (cardCount <= 0) {
      return 1;
    }
    int columns = columnCount(width, preferredColumns, cardCount);
    return (cardCount + columns - 1) / columns;
  }

  private static int columnCount(int width, int preferredColumns, int cardCount) {
    int fitting = Math.max(1, width / MIN_COLUMN_WIDTH);
    return Math.max(1, Math.min(cardCount, Math.min(preferredColumns, fitting)));
  }

  /** 单张卡片保留真实 Button 命中层，保证生产输入链能识别并记录这次选择。 */
  public static final class CardNodeV1 extends UiContainer {
    private final UiCardGridViewContentV1.CardV1 card;
    private final Column body;
    private final Button overlay;
    private boolean hovered;

    private CardNodeV1(UiCardGridViewContentV1.CardV1 card, String controlId) {
      super(UiStyle.of().fillWidth(true).fillHeight(true));
      this.card = Objects.requireNonNull(card, "card");
      UiTheme.Colors colors = UiTheme.defaults().colors();
      Row header =
          new Row(
              UiStyle.of().fillWidth(true).height(20).gap(6),
              badgeText(card.badge(), card.tone().argb(colors)),
              titleNode(card, colors),
              statusNode(card.status(), card.tone().argb(colors)));
      Row metrics =
          new Row(
              UiStyle.of().fillWidth(true).height(20).gap(6),
              metricText(card.metric(), colors.text(), 0.42f),
              new Space(UiStyle.weight(1f).height(1)),
              metricText(card.value(), card.tone().argb(colors), 0.28f));
      Row footer =
          new Row(
              UiStyle.of().fillWidth(true).height(18).gap(6),
              metricText(card.footerLeft(), colors.mutedText(), 0.58f),
              metricText(card.footerRight(), colors.mutedText(), 0.42f));
      body =
          new Column(
              UiStyle.of().fillWidth(true).fillHeight(true).padding(10).gap(4),
              header,
              metrics,
              new Space(UiStyle.of().fillWidth(true).fillHeight(true)),
              footer);
      overlay =
          new Button(
              UiStyle.of().fillWidth(true).fillHeight(true),
              "",
              UiTextStyle.singleLine("default", 12),
              colors.text(),
              UiTheme.defaults().colors().focus(),
              ignored -> {
                card.action().run();
                return true;
              },
              false);
      overlay.setEnabled(card.enabled());
      overlay.setSelected(card.selected());
      if (!controlId.isEmpty()) {
        UiProductionDataChainV1.bindControl(overlay, controlId);
      }
      addChild(body);
      addChild(overlay);
    }

    public UiCardGridViewContentV1.CardV1 card() {
      return card;
    }

    public Button overlayButton() {
      return overlay;
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(
          style(), widthSpec, heightSpec, Math.max(1, preferredOr(widthSpec, 300)), CARD_HEIGHT);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      UiLayoutPass.layoutChild(body, assignedBounds, context);
      UiLayoutPass.layoutChild(overlay, assignedBounds, context);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    public boolean handleInput(UiInputEventV1 event) {
      Objects.requireNonNull(event, "event");
      if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE && card.enabled()) {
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
      float radius = UiRoundedGlassPaintV1.CARD_RADIUS;
      int tone = card.tone().argb(colors);
      int surface = colors.surface();
      if (card.selected()) {
        surface = TradingWorkstationPaletteV1.mixRgb(surface, colors.focus(), 0.075f);
      }
      surface = TradingWorkstationPaletteV1.mixRgb(surface, tone, card.enabled() ? 0.028f : 0.014f);
      UiRoundedGlassPaintV1.fillPanel(context, bounds(), surface, 1f, radius);
      if (card.selected()) {
        UiRoundedGlassPaintV1.outlinePanel(context, bounds(), colors.focus(), 0.90f, 1.7f, radius);
      } else {
        UiRoundedGlassPaintV1.outlinePanel(
            context,
            bounds(),
            hovered ? colors.focus() : colors.border(),
            hovered ? 0.56f : 0.42f,
            1f,
            radius);
      }
      if (card.hasProgress()) {
        float progressY = Math.max(bounds().y() + 48f, bounds().bottom() - 32f);
        UiRect track =
            UiRect.of(bounds().x() + 10f, progressY, Math.max(1f, bounds().width() - 20f), 8f);
        UiRoundedGlassPaintV1.fillArmor(context, track, colors.rail(), 1f, 4f);
        float fillWidth = Math.max(4f, track.width() * card.progress());
        UiRoundedGlassPaintV1.fillArmor(
            context,
            UiRect.of(track.x(), track.y(), Math.min(track.width(), fillWidth), track.height()),
            tone,
            card.enabled() ? 0.96f : 0.45f,
            4f);
      }
      super.paint(context);
    }

    private void setHovered(boolean value) {
      if (hovered == value) {
        return;
      }
      hovered = value;
      invalidate(bounds());
    }

    private static Text badgeText(String value, int tone) {
      return new Text(
          UiStyle.of().width(46).fillHeight(true),
          value,
          UiTextStyle.singleLine("insignia15LTaa", 13).ellipsize(true),
          tone,
          1f);
    }

    private static Text titleNode(UiCardGridViewContentV1.CardV1 card, UiTheme.Colors colors) {
      int color = card.titleColorArgb() != 0 ? card.titleColorArgb() : colors.text();
      return new Text(
          UiStyle.weight(1f).fillHeight(true),
          card.title(),
          UiTextStyle.singleLine("insignia15LTaa", 15).ellipsize(true),
          color,
          card.enabled() ? 1f : 0.58f);
    }

    private static Text statusNode(String value, int tone) {
      return new Text(
          UiStyle.of().width(82).fillHeight(true),
          value,
          UiTextStyle.singleLine("default", 12).alignment(UiTextAlignment.RIGHT).ellipsize(true),
          tone,
          1f);
    }

    private static Text metricText(String value, int color, float weight) {
      return new Text(
          UiStyle.weight(weight).fillHeight(true),
          value,
          UiTextStyle.singleLine("default", 13).ellipsize(true),
          color,
          1f);
    }

    private static int preferredOr(MeasureSpec spec, int fallback) {
      return spec.mode() == MeasureSpec.Mode.UNSPECIFIED ? fallback : Math.max(1, spec.size());
    }
  }
}
