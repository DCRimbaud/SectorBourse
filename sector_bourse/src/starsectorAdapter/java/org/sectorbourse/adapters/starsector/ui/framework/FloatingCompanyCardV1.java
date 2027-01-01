/*
 * 职责：在共享非模态浮窗框架上绘制公司热力图的标题、指标、进入交易、自选切换和关闭动作。
 * 数据流：不可变 CompanyCardV1 提供文字、指标、状态和动作；位置拖动由 FloatingWindowV1 交给父视图。
 * 边界：卡片只覆盖自身矩形并接收自身命中，卡片外事件继续落到热力图和筛选轨；不读取快照或直接改交易状态。
 * 失败语义：公司标识或指标数量变化时必须重建整卡，禁止把新指标写进旧公司结构。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 公司热力图使用的可拖动非模态浮卡。 */
final class FloatingCompanyCardV1 extends FloatingWindowV1 {
  /** 浮动卡默认宽度；父视图在极窄面板中再等比夹紧。 */
  static final int PREFERRED_WIDTH = 304;

  private static final int SUBTITLE_HEIGHT = 18;
  private static final int METRIC_LABEL_HEIGHT = UiLogicalFontV1.visualLineHeight("default");
  // 英文状态值可能在半宽列内换成两行；按 default12bold 的两倍视觉行高预留，不能沿用旧的 32px。
  private static final int METRIC_VALUE_HEIGHT =
      UiLogicalFontV1.visualLineHeight("default12bold") * 2 + 1;
  private static final int METRIC_HEIGHT = METRIC_LABEL_HEIGHT + METRIC_VALUE_HEIGHT;
  private static final int METRIC_GAP = 6;
  private static final int SECTION_GAP = 8;
  private static final int DETAIL_TITLE_HEIGHT =
      UiLogicalFontV1.visualLineHeight("default12bold") + 2;
  private static final int DETAIL_TITLE_GAP = 4;
  private static final int DETAIL_ROW_HEIGHT =
      Math.max(
              UiLogicalFontV1.visualLineHeight("default"),
              UiLogicalFontV1.visualLineHeight("default12bold"))
          + 4;
  private static final int DETAIL_ROW_GAP = 2;
  private static final int DETAIL_COLUMN_GAP = 8;
  private static final int ACTION_HEIGHT = 34;
  private static final int BUTTON_GAP = 6;

  private MarketScreenerContentV1.CompanyCardV1 card;
  private final Text subtitle;
  private final List<Text> metricLabels;
  private final List<Text> metricValues;
  private final Text detailTitle;
  private final List<Text> detailLabels;
  private final List<Text> detailValues;
  private final Button enterTradeButton;
  private final Button watchlistButton;
  private final List<UiNode> focusTargets;
  private UiTheme appliedTheme;

  FloatingCompanyCardV1(MarketScreenerContentV1.CompanyCardV1 card, MoveHandlerV1 moveHandler) {
    super(
        Objects.requireNonNull(card, "card").name(),
        card.closeLabel(),
        "@market-company-card-close",
        moveHandler);
    this.card = card;
    UiTheme.Colors colors = UiTheme.defaults().colors();
    subtitle =
        new Text(
            UiStyle.of().fillWidth(true),
            card.subtitle(),
            UiTextStyle.singleLine("default", 13).wrap(true, 1).ellipsize(false),
            colors.mutedText(),
            1f);
    metricLabels = new ArrayList<Text>(card.metrics().size());
    metricValues = new ArrayList<Text>(card.metrics().size());
    for (int index = 0; index < card.metrics().size(); index++) {
      metricLabels.add(
          new Text(
              UiStyle.of().fillWidth(true),
              "",
              UiTextStyle.singleLine("default", 12).wrap(true, 1).ellipsize(false),
              colors.mutedText(),
              0.94f));
      metricValues.add(
          new Text(
              UiStyle.of().fillWidth(true),
              "",
              UiTextStyle.singleLine("default12bold", 15).wrap(true, 2).ellipsize(false).lineGap(1),
              colors.text(),
              1f));
    }
    detailTitle =
        new Text(
            UiStyle.of().fillWidth(true),
            card.detailTitle(),
            UiTextStyle.singleLine("default12bold", 13).wrap(true, 1).ellipsize(false),
            colors.info(),
            1f);
    detailLabels = new ArrayList<Text>(card.detailRows().size());
    detailValues = new ArrayList<Text>(card.detailRows().size());
    for (int index = 0; index < card.detailRows().size(); index++) {
      detailLabels.add(
          new Text(
              UiStyle.of().fillWidth(true),
              "",
              UiTextStyle.singleLine("default", 12).wrap(true, 1).ellipsize(false),
              colors.mutedText(),
              0.94f));
      detailValues.add(
          new Text(
              UiStyle.of().fillWidth(true),
              "",
              UiTextStyle.singleLine("default12bold", 13)
                  .alignment(UiTextAlignment.RIGHT)
                  .wrap(true, 1)
                  .ellipsize(false),
              colors.text(),
              1f));
    }
    enterTradeButton =
        new Button(
            UiStyle.of(),
            card.enterTradeLabel(),
            UiTextStyle.singleLine("default12bold", 14)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 2)
                .ellipsize(false),
            colors.focus(),
            ignored -> {
              this.card.enterTradeAction().run();
              return true;
            });
    watchlistButton =
        new Button(
            UiStyle.of(),
            card.watchlistLabel(),
            UiTextStyle.singleLine("default12", 14)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 2)
                .ellipsize(false),
            colors.text(),
            ignored -> {
              this.card.watchlistAction().run();
              return true;
            });
    UiProductionDataChainV1.bindControl(enterTradeButton, "@market-company-card-enter-trade");
    UiProductionDataChainV1.bindControl(watchlistButton, "@market-company-card-watchlist");
    addChild(subtitle);
    for (int index = 0; index < metricLabels.size(); index++) {
      addChild(metricLabels.get(index));
      addChild(metricValues.get(index));
    }
    if (!detailLabels.isEmpty()) {
      addChild(detailTitle);
      for (int index = 0; index < detailLabels.size(); index++) {
        addChild(detailLabels.get(index));
        addChild(detailValues.get(index));
      }
    }
    addChild(enterTradeButton);
    addChild(watchlistButton);
    List<UiNode> targets = new ArrayList<UiNode>(3);
    targets.add(closeButton());
    targets.add(enterTradeButton);
    targets.add(watchlistButton);
    focusTargets = Collections.unmodifiableList(targets);
    applyContent(card);
    // 子类字段初始化完成后再绑定关闭动作；原地换卡后回调仍读取当前 card。
    setCloseAction(() -> card.closeAction().run());
  }

  /** 返回当前卡片对应的公司标识。 */
  String instrumentId() {
    return card.instrumentId();
  }

  /** 返回指标数量；数量变化时父视图必须重建卡片节点。 */
  int metricCount() {
    return metricLabels.size();
  }

  /** 返回“公司与持仓”详情行数；父视图用它确认结构未变化。 */
  int detailRowCount() {
    return detailLabels.size();
  }

  List<UiNode> focusTargets() {
    return focusTargets;
  }

  Button enterTradeButton() {
    return enterTradeButton;
  }

  Button watchlistButton() {
    return watchlistButton;
  }

  /**
   * 原地刷新同一家公司的浮卡内容。
   *
   * <p>标题、指标和按钮全部先通过不可变结构检查再写入；拖动位置不回写这里，父视图继续使用当前 会话位置，避免快照刷新把玩家刚拖好的卡片弹回默认角落。
   */
  void updateContent(MarketScreenerContentV1.CompanyCardV1 next, MoveHandlerV1 nextMoveHandler) {
    MarketScreenerContentV1.CompanyCardV1 checked = Objects.requireNonNull(next, "next");
    if (!card.instrumentId().equals(checked.instrumentId())
        || card.metrics().size() != checked.metrics().size()
        || card.detailRows().size() != checked.detailRows().size()) {
      throw new IllegalArgumentException("company card structure changed without rebuild");
    }
    setMoveHandler(Objects.requireNonNull(nextMoveHandler, "nextMoveHandler"));
    card = checked;
    applyContent(checked);
  }

  @Override
  protected int preferredWidth() {
    return PREFERRED_WIDTH;
  }

  @Override
  protected int preferredHeight() {
    int metricRows = (metricLabels.size() + 1) / 2;
    int detailHeight = detailBlockHeight();
    return PADDING
        + HEADER_HEIGHT
        + HEADER_GAP
        + SUBTITLE_HEIGHT
        + SECTION_GAP
        + metricRows * METRIC_HEIGHT
        + Math.max(0, metricRows - 1) * METRIC_GAP
        + detailHeight
        + SECTION_GAP
        + ACTION_HEIGHT
        + PADDING;
  }

  /** 计算详情分区总高度；没有详情行时完全不占位，旧浮卡结构保持原高度。 */
  private int detailBlockHeight() {
    if (detailLabels.isEmpty()) {
      return 0;
    }
    return SECTION_GAP
        + DETAIL_TITLE_HEIGHT
        + DETAIL_TITLE_GAP
        + detailLabels.size() * DETAIL_ROW_HEIGHT
        + Math.max(0, detailLabels.size() - 1) * DETAIL_ROW_GAP;
  }

  @Override
  protected void layoutBody(UiRect assignedBounds, UiTextMeasureContext context, int bodyTop) {
    int x = Math.round(assignedBounds.x()) + PADDING;
    int width = Math.max(1, Math.round(assignedBounds.width()) - PADDING * 2);
    UiLayoutPass.layoutChild(subtitle, UiRect.of(x, bodyTop, width, SUBTITLE_HEIGHT), context);
    int metricsY = bodyTop + SUBTITLE_HEIGHT + SECTION_GAP;
    int metricRows = (metricLabels.size() + 1) / 2;
    int columnWidth = Math.max(1, (width - METRIC_GAP) / 2);
    for (int index = 0; index < metricLabels.size(); index++) {
      int column = index % 2;
      int row = index / 2;
      int cellX = x + column * (columnWidth + METRIC_GAP);
      int cellY = metricsY + row * (METRIC_HEIGHT + METRIC_GAP);
      UiLayoutPass.layoutChild(
          metricLabels.get(index),
          UiRect.of(cellX, cellY, columnWidth, METRIC_LABEL_HEIGHT),
          context);
      UiLayoutPass.layoutChild(
          metricValues.get(index),
          UiRect.of(cellX, cellY + METRIC_LABEL_HEIGHT, columnWidth, METRIC_VALUE_HEIGHT),
          context);
    }
    if (!detailLabels.isEmpty()) {
      int detailTop =
          metricsY
              + metricRows * METRIC_HEIGHT
              + Math.max(0, metricRows - 1) * METRIC_GAP
              + SECTION_GAP;
      UiLayoutPass.layoutChild(
          detailTitle, UiRect.of(x, detailTop, width, DETAIL_TITLE_HEIGHT), context);
      int valueWidth = Math.max(64, Math.round(width * 0.46f));
      int labelWidth = Math.max(1, width - valueWidth - DETAIL_COLUMN_GAP);
      int rowY = detailTop + DETAIL_TITLE_HEIGHT + DETAIL_TITLE_GAP;
      for (int index = 0; index < detailLabels.size(); index++) {
        UiLayoutPass.layoutChild(
            detailLabels.get(index), UiRect.of(x, rowY, labelWidth, DETAIL_ROW_HEIGHT), context);
        UiLayoutPass.layoutChild(
            detailValues.get(index),
            UiRect.of(x + labelWidth + DETAIL_COLUMN_GAP, rowY, valueWidth, DETAIL_ROW_HEIGHT),
            context);
        rowY += DETAIL_ROW_HEIGHT + DETAIL_ROW_GAP;
      }
    }
    int actionsY = Math.round(assignedBounds.bottom()) - PADDING - ACTION_HEIGHT;
    int buttonWidth = Math.max(1, (width - BUTTON_GAP) / 2);
    UiLayoutPass.layoutChild(
        enterTradeButton, UiRect.of(x, actionsY, buttonWidth, ACTION_HEIGHT), context);
    UiLayoutPass.layoutChild(
        watchlistButton,
        UiRect.of(x + buttonWidth + BUTTON_GAP, actionsY, buttonWidth, ACTION_HEIGHT),
        context);
  }

  @Override
  public void paint(UiRenderContext context) {
    applyThemeColors(context.theme());
    super.paint(context);
  }

  private void applyContent(MarketScreenerContentV1.CompanyCardV1 value) {
    subtitle.setText(value.subtitle());
    for (int index = 0; index < metricLabels.size(); index++) {
      MarketScreenerContentV1.CardMetricV1 metric = value.metrics().get(index);
      metricLabels.get(index).setText(metric.label());
      metricValues.get(index).setText(metric.value());
    }
    detailTitle.setText(value.detailTitle());
    for (int index = 0; index < detailLabels.size(); index++) {
      MarketScreenerContentV1.CardMetricV1 row = value.detailRows().get(index);
      detailLabels.get(index).setText(row.label());
      detailValues.get(index).setText(row.value());
    }
    enterTradeButton.setLabel(value.enterTradeLabel());
    watchlistButton.setLabel(value.watchlistLabel());
    watchlistButton.setSelected(value.watchlistSelected());
    // 原地刷新可能只改变周期涨跌方向；强制按当前内容重新解析文字色，不能因主题未变沿用上一次 tone。
    appliedTheme = null;
    applyThemeColors(UiTheme.defaults());
    invalidateLayout();
  }

  private void applyThemeColors(UiTheme theme) {
    if (appliedTheme == theme) {
      return;
    }
    appliedTheme = theme;
    UiTheme.Colors colors = theme.colors();
    int surface = colors.surfaceAlternate();
    configureHeader(
        card.name(), colors.readableText(card.nameColorArgb(), surface), card.closeLabel());
    subtitle.setColorArgb(colors.readableText(colors.mutedText(), surface));
    for (int index = 0; index < metricLabels.size(); index++) {
      metricLabels.get(index).setColorArgb(colors.readableText(colors.mutedText(), surface));
      MarketScreenerContentV1.CardMetricV1 metric = card.metrics().get(index);
      metricValues
          .get(index)
          .setColorArgb(colors.readableText(metric.tone().argb(colors), surface));
    }
    if (!detailLabels.isEmpty()) {
      detailTitle.setColorArgb(colors.readableText(colors.info(), surface));
      for (int index = 0; index < detailLabels.size(); index++) {
        detailLabels.get(index).setColorArgb(colors.readableText(colors.mutedText(), surface));
        MarketScreenerContentV1.CardMetricV1 row = card.detailRows().get(index);
        detailValues.get(index).setColorArgb(colors.readableText(row.tone().argb(colors), surface));
      }
    }
  }
}
