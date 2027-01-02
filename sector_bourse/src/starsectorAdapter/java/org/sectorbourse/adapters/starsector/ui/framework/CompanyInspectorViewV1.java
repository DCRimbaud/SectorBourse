/*
 * 职责：以三张共享 retained 卡片呈现公司页右侧的交易快照、我的持仓与公司状态。
 * 数据流：不可变 CompanyInspectorContentV1 先构造稳定文本、胶囊和按钮，再交给唯一 ScrollView 测量布局。
 * 不变量：卡片的标签、数值、按钮和覆盖进度都来源于同一份内容；无持仓或无估值时显示业务层给定占位。
 * 边界：不读取快照、不计算收益或保证金、不执行交易；动作只调用内容携带的回调。
 * 失败语义：非法尺寸/内容由视图与内容构造期拒绝；窄宽度下文本按真实测量省略且不越出卡片。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 公司研究页右侧检查器的生产 retained 视图。 */
public final class CompanyInspectorViewV1 extends UiContainer {
  private static final int RADIUS = 10;
  private static final int CARD_GAP = 10;
  // 详情改为全宽单列后卡片会增高，但右栏本来就有唯一 ScrollView；优先保证文字完整可读，
  // 不再把两列数据硬塞进半宽格子制造右端截断。
  private static final int QUOTE_HEIGHT = 224;
  private static final int HOLDING_HEIGHT = 214;

  private final int width;
  private final int height;
  private final ScrollView scrollView;
  private final QuoteCardView quoteCard;
  private final HoldingCardView holdingCard;
  private final StatusCardView statusCard;
  private final List<UiNode> focusTargets;

  public CompanyInspectorViewV1(int width, int height, CompanyInspectorContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("company inspector requires positive size");
    }
    this.width = width;
    this.height = height;
    CompanyInspectorContentV1 checked = Objects.requireNonNull(content, "content");
    UiProductionDataChainV1.bindField(this, "company.research.content");
    quoteCard = new QuoteCardView(checked.quote());
    holdingCard = new HoldingCardView(checked.holding());
    // 交易快照与持仓卡保持固定高度；状态卡至少填满剩余视口，让“查看全部公告”稳定停在
    // 面板底部，而不是在内容结束后留下大片空白。内容超过视口时仍由外层 ScrollView 滚动。
    int remainingForStatus = Math.max(0, height - 8 - QUOTE_HEIGHT - HOLDING_HEIGHT - CARD_GAP * 2);
    statusCard = new StatusCardView(checked.status(), remainingForStatus);
    Column cards =
        new Column(UiStyle.of().fillWidth(true).gap(CARD_GAP), quoteCard, holdingCard, statusCard);
    scrollView = new ScrollView(UiStyle.of().fillWidth(true).fillHeight(true).padding(4), cards);
    addChild(scrollView);
    List<UiNode> targets = new ArrayList<UiNode>();
    targets.add(scrollView);
    targets.addAll(quoteCard.focusTargets());
    targets.addAll(statusCard.focusTargets());
    focusTargets = Collections.unmodifiableList(targets);
  }

  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The inspector owns the single scroll viewport used by focus and test contracts.")
  public ScrollView scrollView() {
    return scrollView;
  }

  public Button quoteActionButton() {
    return quoteCard.actionButton();
  }

  public Button statusActionButton() {
    return statusCard.actionButton();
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
    UiLayoutPass.layoutChild(scrollView, assignedBounds, context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    // 右侧检查器是公司页一级容器：一整次画出有厚度的凹凸装甲框，内部三张卡仍是单层切角。
    UiRoundedGlassPaintV1.fillArmorLayered(
        context, bounds(), context.theme().colors().surface(), 1f, RADIUS);
    super.paint(context);
  }

  private abstract static class InspectorCardView extends UiContainer {
    protected InspectorCardView(int fixedHeight) {
      super(UiStyle.of().fillWidth(true).height(fixedHeight));
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
    }

    @Override
    public MeasureResult measure(
        MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
      int preferredWidth =
          widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED ? 320 : Math.max(1, widthSpec.size());
      return UiSizing.resolve(
          style(), widthSpec, heightSpec, preferredWidth, style().fixedHeight());
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }
  }

  private static final class QuoteCardView extends InspectorCardView {
    private final CompanyInspectorContentV1.QuoteV1 quote;
    private final Text title;
    private final UiPillV1 status;
    private final Text price;
    private final Text change;
    private final List<Text> labels;
    private final List<Text> values;
    private final Button action;

    private QuoteCardView(CompanyInspectorContentV1.QuoteV1 quote) {
      super(QUOTE_HEIGHT);
      this.quote = quote;
      UiTheme.Colors colors = UiTheme.defaults().colors();
      title =
          text(
              UiStyle.weight(1f).fillHeight(true),
              quote.title(),
              "insignia15LTaa",
              20,
              colors.text());
      status =
          new UiPillV1(
              quote.statusLabel(), quote.statusTone().argb(colors), false, UiPillV1.DEFAULT_HEIGHT);
      price =
          text(
              UiStyle.weight(1f).fillHeight(true),
              quote.price(),
              "default20bold",
              26,
              colors.text());
      change =
          textRight(
              UiStyle.of().fillHeight(true),
              quote.change().isEmpty() ? " " : quote.change(),
              "default13bold",
              18,
              quote.changeTone().argb(colors));
      List<Text> createdLabels = new ArrayList<Text>();
      List<Text> createdValues = new ArrayList<Text>();
      for (CompanyInspectorContentV1.KeyValueV1 detail : quote.details()) {
        createdLabels.add(
            text(
                UiStyle.weight(0.42f).fillHeight(true),
                detail.label(),
                "default12",
                19,
                colors.mutedText()));
        createdValues.add(
            textRight(
                UiStyle.weight(0.58f).fillHeight(true),
                detail.value(),
                "default13bold",
                20,
                detail.tone().argb(colors)));
      }
      labels = Collections.unmodifiableList(createdLabels);
      values = Collections.unmodifiableList(createdValues);
      action =
          new Button(
              UiStyle.of().fillWidth(true).height(28).padding(3),
              quote.actionLabel(),
              UiTextStyle.singleLine("insignia15LTaa", 18)
                  .alignment(UiTextAlignment.CENTER)
                  .wrap(true, 1)
                  .ellipsize(false),
              colors.inkFor(colors.primaryAction()),
              colors.primaryAction(),
              ignored -> {
                quote.action().run();
                return true;
              },
              true);
      action.setEnabled(quote.actionEnabled());
      // 主操作按钮启用时使用实心主操作色；禁用时 Button 会优先绘制中性禁用表面，
      // 因此保留 selected=true 不会让不可交易状态看起来仍可点击。
      action.setSelected(true);
      UiProductionDataChainV1.bindControl(action, "@company-inspector-trade");
      addChild(title);
      addChild(status);
      addChild(price);
      addChild(change);
      for (int index = 0; index < labels.size(); index++) {
        addChild(labels.get(index));
        addChild(values.get(index));
      }
      if (!quote.actionLabel().isEmpty()) {
        addChild(action);
      }
    }

    List<UiNode> focusTargets() {
      return quote.actionLabel().isEmpty()
          ? Collections.<UiNode>emptyList()
          : Collections.<UiNode>singletonList(action);
    }

    private Button actionButton() {
      return action;
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int x = Math.round(assignedBounds.x()) + 14;
      int y = Math.round(assignedBounds.y()) + 12;
      int w = Math.max(1, Math.round(assignedBounds.width()) - 28);
      int pillWidth =
          Math.max(
              76,
              Math.min(
                  Math.max(92, w / 2),
                  status
                          .measure(
                              MeasureSpec.unspecified(),
                              MeasureSpec.exactly(UiPillV1.DEFAULT_HEIGHT),
                              context)
                          .width()
                      + 12));
      int pillHeight = UiPillV1.DEFAULT_HEIGHT;
      int titleWidth = Math.max(1, w - pillWidth - 8);
      UiLayoutPass.layoutChild(title, UiRect.of(x, y, titleWidth, 22), context);
      UiLayoutPass.layoutChild(
          status, UiRect.of(x + w - pillWidth, y, pillWidth, pillHeight), context);

      int priceWidth = Math.max(1, w - 92);
      UiLayoutPass.layoutChild(price, UiRect.of(x, y + 35, priceWidth, 32), context);
      UiLayoutPass.layoutChild(change, UiRect.of(x + priceWidth + 6, y + 38, 86, 22), context);

      int detailTop = y + 76;
      int rowHeight = 24;
      for (int index = 0; index < labels.size(); index++) {
        // 每项独占整行，标签与数值按 42/58 分配。原先把两项再拆成半列，金额和英文势力名
        // 只剩几十像素，必然出现截图中的右端截断。
        int labelWidth = Math.round(w * 0.42f);
        int cellY = detailTop + index * rowHeight;
        UiLayoutPass.layoutChild(
            labels.get(index), UiRect.of(x, cellY, Math.max(1, labelWidth), rowHeight), context);
        UiLayoutPass.layoutChild(
            values.get(index),
            UiRect.of(x + labelWidth + 8, cellY, Math.max(1, w - labelWidth - 8), rowHeight),
            context);
      }
      UiLayoutPass.layoutChild(
          action,
          quote.actionLabel().isEmpty()
              ? UiRect.EMPTY
              : UiRect.of(x, Math.round(assignedBounds.bottom()) - 38, w, 28),
          context);
    }

    @Override
    public void paint(UiRenderContext context) {
      paintCardSurface(context, bounds(), context.theme().colors().surface(), RADIUS);
      super.paint(context);
    }
  }

  private static final class HoldingCardView extends InspectorCardView {
    private final CompanyInspectorContentV1.HoldingV1 holding;
    private final Text title;
    private final Text quantity;
    private final List<Text> labels;
    private final List<Text> values;
    private final Text footer;

    private HoldingCardView(CompanyInspectorContentV1.HoldingV1 holding) {
      super(HOLDING_HEIGHT);
      this.holding = holding;
      UiTheme.Colors colors = UiTheme.defaults().colors();
      title =
          text(
              UiStyle.weight(1f).fillHeight(true),
              holding.title(),
              "insignia15LTaa",
              20,
              colors.text());
      quantity =
          textRight(
              UiStyle.of().fillHeight(true),
              holding.quantity(),
              "default16bold",
              22,
              colors.text());
      List<Text> createdLabels = new ArrayList<Text>();
      List<Text> createdValues = new ArrayList<Text>();
      for (CompanyInspectorContentV1.KeyValueV1 detail : holding.details()) {
        createdLabels.add(
            text(
                UiStyle.weight(0.46f).fillHeight(true),
                detail.label(),
                "default12",
                19,
                colors.mutedText()));
        createdValues.add(
            textRight(
                UiStyle.weight(0.54f).fillHeight(true),
                detail.value(),
                "default13bold",
                20,
                detail.tone().argb(colors)));
      }
      labels = Collections.unmodifiableList(createdLabels);
      values = Collections.unmodifiableList(createdValues);
      footer =
          text(UiStyle.of().fillWidth(true), holding.footer(), "default12", 18, colors.mutedText());
      addChild(title);
      addChild(quantity);
      for (int index = 0; index < labels.size(); index++) {
        addChild(labels.get(index));
        addChild(values.get(index));
      }
      addChild(footer);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int x = Math.round(assignedBounds.x()) + 14;
      int y = Math.round(assignedBounds.y()) + 12;
      int w = Math.max(1, Math.round(assignedBounds.width()) - 28);
      int quantityWidth = Math.min(120, Math.max(60, w / 3));
      UiLayoutPass.layoutChild(
          title, UiRect.of(x, y, Math.max(1, w - quantityWidth - 6), 22), context);
      UiLayoutPass.layoutChild(
          quantity, UiRect.of(x + w - quantityWidth, y, quantityWidth, 22), context);
      int detailTop = y + 52;
      for (int index = 0; index < labels.size(); index++) {
        // 持仓详情同样改为整行一条，给“月股息 / 13.70K cr”之类中英混合值保留完整宽度。
        int labelWidth = Math.round(w * 0.46f);
        int cellY = detailTop + index * 25;
        UiLayoutPass.layoutChild(
            labels.get(index), UiRect.of(x, cellY, Math.max(1, labelWidth), 23), context);
        UiLayoutPass.layoutChild(
            values.get(index),
            UiRect.of(x + labelWidth + 8, cellY, Math.max(1, w - labelWidth - 8), 23),
            context);
      }
      UiLayoutPass.layoutChild(
          footer, UiRect.of(x, Math.round(assignedBounds.bottom()) - 28, w, 18), context);
    }

    @Override
    public void paint(UiRenderContext context) {
      UiTheme.Colors colors = context.theme().colors();
      UiRect card = bounds();
      paintCardSurface(context, card, colors.surface(), RADIUS);
      if (!card.isPositive()) {
        return;
      }
      float progressY = card.y() + 42f;
      UiRect track = UiRect.of(card.x() + 14f, progressY, Math.max(1f, card.width() - 28f), 8f);
      UiRoundedGlassPaintV1.fillArmor(context, track, colors.rail(), 1f, 4f);
      float fillWidth =
          Math.max(holding.progress() > 0f ? 4f : 0f, track.width() * holding.progress());
      if (fillWidth > 0f) {
        UiRoundedGlassPaintV1.fillArmor(
            context,
            UiRect.of(track.x(), track.y(), Math.min(track.width(), fillWidth), track.height()),
            colors.focus(),
            0.92f,
            4f);
      }
      super.paint(context);
    }
  }

  private static final class StatusCardView extends InspectorCardView {
    private final CompanyInspectorContentV1.StatusV1 status;
    private final Text title;
    private final UiPillV1 statusPill;
    private final List<Text> labels;
    private final List<Text> values;
    private final Text coverageLabel;
    private final Text coverageValue;
    private final Text coverageBreakdownTitle;
    private final boolean showCoverageBreakdownTitle;
    private final List<Text> coverageLabels;
    private final List<Text> coverageValues;
    private final Button action;
    private final int cardHeight;

    private StatusCardView(CompanyInspectorContentV1.StatusV1 status, int minimumHeight) {
      super(Math.max(statusCardHeight(status), minimumHeight));
      this.status = status;
      cardHeight = Math.max(statusCardHeight(status), minimumHeight);
      UiTheme.Colors colors = UiTheme.defaults().colors();
      title =
          text(
              UiStyle.weight(1f).fillHeight(true),
              status.title(),
              "insignia15LTaa",
              20,
              colors.text());
      statusPill =
          new UiPillV1(
              status.statusLabel(),
              status.statusTone().argb(colors),
              false,
              UiPillV1.DEFAULT_HEIGHT);
      List<Text> createdLabels = new ArrayList<Text>();
      List<Text> createdValues = new ArrayList<Text>();
      for (CompanyInspectorContentV1.KeyValueV1 row : status.rows()) {
        createdLabels.add(
            text(
                UiStyle.weight(0.58f).fillHeight(true),
                row.label(),
                "default12",
                16,
                colors.mutedText()));
        createdValues.add(
            textRight(
                UiStyle.weight(0.42f).fillHeight(true),
                row.value(),
                "default12bold",
                16,
                row.tone().argb(colors)));
      }
      labels = Collections.unmodifiableList(createdLabels);
      values = Collections.unmodifiableList(createdValues);
      coverageLabel =
          text(UiStyle.weight(1f), status.coverageLabel(), "default12", 16, colors.mutedText());
      coverageValue =
          textRight(UiStyle.of(), status.coverageValue(), "default13bold", 20, colors.focus());
      showCoverageBreakdownTitle =
          !status.coverageRows().isEmpty() && !status.coverageBreakdownTitle().isEmpty();
      coverageBreakdownTitle =
          showCoverageBreakdownTitle
              ? text(
                  UiStyle.of().fillWidth(true),
                  status.coverageBreakdownTitle(),
                  "default12bold",
                  // default12 提升到 14px 后视觉行盒为 17px；16px 会裁掉字形顶部/底部。
                  18,
                  colors.mutedText())
              : null;
      List<Text> createdCoverageLabels = new ArrayList<Text>();
      List<Text> createdCoverageValues = new ArrayList<Text>();
      for (CompanyInspectorContentV1.CoverageRowV1 row : status.coverageRows()) {
        createdCoverageLabels.add(
            text(UiStyle.weight(1f), row.label(), "default12", 16, colors.mutedText()));
        createdCoverageValues.add(
            textRight(UiStyle.of(), row.value(), "default12bold", 16, row.tone().argb(colors)));
      }
      coverageLabels = Collections.unmodifiableList(createdCoverageLabels);
      coverageValues = Collections.unmodifiableList(createdCoverageValues);
      action =
          new Button(
              UiStyle.of().fillWidth(true).height(28).padding(3),
              status.actionLabel(),
              UiTextStyle.singleLine("insignia15LTaa", 18)
                  .alignment(UiTextAlignment.CENTER)
                  .wrap(true, 1)
                  .ellipsize(false),
              colors.focus(),
              ignored -> {
                status.action().run();
                return true;
              });
      action.setEnabled(status.actionEnabled());
      UiProductionDataChainV1.bindControl(action, "@company-inspector-news");
      addChild(title);
      addChild(statusPill);
      for (int index = 0; index < labels.size(); index++) {
        addChild(labels.get(index));
        addChild(values.get(index));
      }
      addChild(coverageLabel);
      addChild(coverageValue);
      if (showCoverageBreakdownTitle) {
        addChild(coverageBreakdownTitle);
      }
      for (int index = 0; index < coverageLabels.size(); index++) {
        addChild(coverageLabels.get(index));
        addChild(coverageValues.get(index));
      }
      if (!status.actionLabel().isEmpty()) {
        addChild(action);
      }
    }

    private static int statusCardHeight(CompanyInspectorContentV1.StatusV1 status) {
      boolean hasBreakdownTitle =
          !status.coverageRows().isEmpty() && !status.coverageBreakdownTitle().isEmpty();
      // 覆盖条顶部固定为“上方信息行之后 +2”；覆盖明细行从该条下方 32px
      // 开始，若存在“覆盖明细”小节标题再多占 22px。底部按钮独立锚定在卡片下缘，
      // 因此这里必须把整段文本/进度条和按钮区域一起算入，防止最后一行被按钮压住。
      int coverageLabelTop = 48 + status.rows().size() * 24;
      int contentEnd =
          coverageLabelTop + 32 + (hasBreakdownTitle ? 22 : 0) + status.coverageRows().size() * 32;
      return Math.max(210, contentEnd + (status.actionLabel().isEmpty() ? 12 : 46));
    }

    List<UiNode> focusTargets() {
      return status.actionLabel().isEmpty()
          ? Collections.<UiNode>emptyList()
          : Collections.<UiNode>singletonList(action);
    }

    private Button actionButton() {
      return action;
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int x = Math.round(assignedBounds.x()) + 14;
      int y = Math.round(assignedBounds.y()) + 12;
      int w = Math.max(1, Math.round(assignedBounds.width()) - 28);
      int pillWidth =
          Math.max(
              84,
              Math.min(
                  Math.max(110, w / 2),
                  statusPill
                          .measure(
                              MeasureSpec.unspecified(),
                              MeasureSpec.exactly(UiPillV1.DEFAULT_HEIGHT),
                              context)
                          .width()
                      + 12));
      UiLayoutPass.layoutChild(title, UiRect.of(x, y, Math.max(1, w - pillWidth - 8), 22), context);
      UiLayoutPass.layoutChild(
          statusPill, UiRect.of(x + w - pillWidth, y, pillWidth, UiPillV1.DEFAULT_HEIGHT), context);
      int rowY = y + 34;
      for (int index = 0; index < labels.size(); index++) {
        int labelWidth = Math.max(1, Math.round(w * 0.58f));
        UiLayoutPass.layoutChild(labels.get(index), UiRect.of(x, rowY, labelWidth, 22), context);
        UiLayoutPass.layoutChild(
            values.get(index),
            UiRect.of(x + labelWidth + 4, rowY, Math.max(1, w - labelWidth - 4), 22),
            context);
        rowY += 24;
      }
      rowY += 2;
      // 覆盖率的右侧数值区按 42% 宽度预留，至少 96px；92.4% / 100.0% 不再贴到边界被省略。
      int coverageValueWidth = Math.min(126, Math.max(96, Math.round(w * 0.42f)));
      UiLayoutPass.layoutChild(
          coverageLabel, UiRect.of(x, rowY, Math.max(1, w - coverageValueWidth - 6), 20), context);
      UiLayoutPass.layoutChild(
          coverageValue,
          UiRect.of(x + w - coverageValueWidth, rowY, coverageValueWidth, 20),
          context);
      // 覆盖条绘制在覆盖标签下方 20..28px；明细行从 +32 开始以留出 4px 间距。
      rowY += 32;
      if (showCoverageBreakdownTitle) {
        UiLayoutPass.layoutChild(coverageBreakdownTitle, UiRect.of(x, rowY, w, 18), context);
        rowY += 22;
      }
      for (int index = 0; index < coverageLabels.size(); index++) {
        UiLayoutPass.layoutChild(
            coverageLabels.get(index),
            UiRect.of(x, rowY, Math.max(1, w - coverageValueWidth - 6), 19),
            context);
        UiLayoutPass.layoutChild(
            coverageValues.get(index),
            UiRect.of(x + w - coverageValueWidth, rowY, coverageValueWidth, 19),
            context);
        rowY += 32;
      }
      if (!status.actionLabel().isEmpty()) {
        UiLayoutPass.layoutChild(
            action, UiRect.of(x, Math.round(assignedBounds.bottom()) - 38, w, 28), context);
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      UiTheme.Colors colors = context.theme().colors();
      UiRect card = bounds();
      paintCardSurface(context, card, colors.surfaceAlternate(), RADIUS);
      if (!card.isPositive()) {
        return;
      }
      int x = Math.round(card.x()) + 14;
      int w = Math.max(1, Math.round(card.width()) - 28);
      // 与 onLayout 共用同一组纵向偏移：信息行从 +46 开始每行 24px，覆盖标签位于
      // 信息行之后 2px，覆盖条位于标签下方 20px；绘制与排版必须保持同源，避免条压住标签。
      int top = Math.round(card.y());
      int coverageLabelTop = top + 48 + status.rows().size() * 24;
      for (int index = 0; index + 1 < status.rows().size(); index++) {
        context.fill(UiRect.of(x, top + 46 + index * 24 + 22.5f, w, 1f), colors.border(), 0.22f);
      }
      UiRect track = UiRect.of(x, coverageLabelTop + 20f, w, 8f);
      UiRoundedGlassPaintV1.fillArmor(context, track, colors.rail(), 1f, 4f);
      float fillWidth = Math.max(4f, track.width() * status.coverageProgress());
      UiRoundedGlassPaintV1.fillArmor(
          context,
          UiRect.of(track.x(), track.y(), Math.min(track.width(), fillWidth), track.height()),
          colors.focus(),
          0.92f,
          4f);

      int firstRowLabelTop = coverageLabelTop + 32 + (showCoverageBreakdownTitle ? 22 : 0);
      for (int index = 0; index < status.coverageRows().size(); index++) {
        CompanyInspectorContentV1.CoverageRowV1 row = status.coverageRows().get(index);
        UiRect rowTrack = UiRect.of(x, firstRowLabelTop + index * 32 + 19, w, 6f);
        UiRoundedGlassPaintV1.fillArmor(context, rowTrack, colors.rail(), 1f, 3f);
        UiRoundedGlassPaintV1.fillArmor(
            context,
            UiRect.of(
                rowTrack.x(),
                rowTrack.y(),
                Math.max(4f, Math.min(rowTrack.width(), rowTrack.width() * row.progress())),
                rowTrack.height()),
            row.tone().argb(colors),
            0.92f,
            3f);
      }
      super.paint(context);
    }
  }

  private static Text text(UiStyle style, String value, String font, int size, int color) {
    return new Text(
        style,
        value == null ? "" : value,
        UiTextStyle.singleLine(font, size).ellipsize(true),
        color,
        1f);
  }

  private static Text textRight(UiStyle style, String value, String font, int size, int color) {
    return new Text(
        style,
        value == null ? "" : value,
        UiTextStyle.singleLine(font, size).alignment(UiTextAlignment.RIGHT).ellipsize(true),
        color,
        1f);
  }

  private static void paintCardSurface(
      UiRenderContext context, UiRect bounds, int fill, float radius) {
    if (!bounds.isPositive()) {
      return;
    }
    // 右侧快照卡与主研究页共用同一实体装甲底板，防止一级区域有厚度而侧栏仍是扁平便签。
    UiRoundedGlassPaintV1.fillPanel(context, bounds, fill, 1f, radius);
  }
}
