/*
 * 职责：把公司概览块的指标条、多空信号、经营覆盖和近期新闻组成响应式 retained 仪表盘。
 * 数据流：同一 OverviewBlockV1 同时供生产 Presenter 与预览构造，本视图只在布局阶段读取已格式化内容。
 * 不变量：宽屏保持目标预览的四卡指标、左右信号/覆盖、下方新闻结构；窄屏按同序纵向展开，所有内容可滚动到达。
 * 边界：不计算财务、情绪或覆盖比例，不读取业务状态；新闻点击动作原样交给卡片节点。
 * 失败语义：非法宽度和内容在构造期拒绝；缺失数据通过业务层已格式化的 N/A 文案体现，不伪造图表柱。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 公司概览页的共享 retained 仪表盘。 */
final class CompanyOverviewViewV1 extends UiContainer {
  private static final int GAP = 10;
  private static final int PANEL_RADIUS = 9;
  private static final int PANEL_PADDING = 14;
  private static final int WIDE_MIN_WIDTH = 620;

  private final int preferredWidth;
  private final int preferredHeight;
  private final MetricStripViewV1 metrics;
  private final SignalPanelNode signal;
  private final CoveragePanelNode coverage;
  private final NewsStripNode news;

  CompanyOverviewViewV1(
      int preferredWidth, int preferredHeight, CompanyResearchContentV1.OverviewBlockV1 content) {
    super(UiStyle.of().fillWidth(true));
    if (preferredWidth <= 0 || preferredHeight <= 0) {
      throw new IllegalArgumentException("company overview requires positive size");
    }
    this.preferredWidth = preferredWidth;
    this.preferredHeight = preferredHeight;
    Objects.requireNonNull(content, "content");
    List<MetricStripViewV1.MetricV1> metricValues =
        new ArrayList<MetricStripViewV1.MetricV1>(content.metrics().metrics().size());
    UiTheme.Colors colors = UiTheme.defaults().colors();
    for (CompanyResearchContentV1.MetricV1 metric : content.metrics().metrics()) {
      metricValues.add(
          new MetricStripViewV1.MetricV1(
              metric.label(),
              metric.value(),
              metric.caption(),
              metric.tone().argb(colors),
              metric.sparkline()));
    }
    metrics = new MetricStripViewV1(Math.max(1, preferredWidth - 4), metricValues);
    signal = new SignalPanelNode(content.signal());
    coverage = new CoveragePanelNode(content.coverage());
    news = new NewsStripNode(content.news());
    addChild(metrics);
    addChild(signal);
    addChild(coverage);
    addChild(news);
  }

  List<UiNode> focusTargets() {
    List<UiNode> targets = new ArrayList<UiNode>(news.focusTargets());
    return Collections.unmodifiableList(targets);
  }

  /** 概览页新闻条同样按新闻行号返回触发卡片，保证 Modal 关闭后焦点回到原卡片。 */
  Button newsActionButtonForRow(String rowId) {
    return news.actionButtonForRow(rowId);
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    int width =
        widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED
            ? preferredWidth
            : Math.max(1, widthSpec.size());
    return UiSizing.resolve(style(), widthSpec, heightSpec, preferredWidth, desiredHeight(width));
  }

  private int desiredHeight(int width) {
    if (width < WIDE_MIN_WIDTH) {
      int metricsHeight =
          metrics
              .measure(MeasureSpec.exactly(Math.max(1, width - 4)), MeasureSpec.unspecified())
              .height();
      int signalHeight = signal.preferredHeight(width);
      int coverageHeight = coverage.preferredHeight(width);
      int newsHeight = news.preferredHeight(width);
      return metricsHeight + signalHeight + coverageHeight + newsHeight + GAP * 3 + 8;
    }
    return Math.max(640, preferredHeight);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int x = Math.round(assignedBounds.x());
    int y = Math.round(assignedBounds.y());
    int width = Math.max(1, Math.round(assignedBounds.width()));
    int height = Math.max(1, Math.round(assignedBounds.height()));
    if (width < WIDE_MIN_WIDTH) {
      layoutNarrow(x, y, width, context);
      return;
    }
    int metricsHeight = Math.max(76, Math.min(104, Math.round(height * 0.15f)));
    UiLayoutPass.layoutChild(metrics, UiRect.of(x, y, width, metricsHeight), context);
    int remaining = Math.max(260, height - metricsHeight - GAP * 2);
    int newsHeight = Math.max(232, Math.min(316, Math.round(remaining * 0.44f)));
    int middleHeight = Math.max(190, remaining - newsHeight);
    int middleY = y + metricsHeight + GAP;
    int leftWidth = Math.round((width - GAP) * 0.64f);
    int rightWidth = Math.max(180, width - GAP - leftWidth);
    UiLayoutPass.layoutChild(signal, UiRect.of(x, middleY, leftWidth, middleHeight), context);
    UiLayoutPass.layoutChild(
        coverage, UiRect.of(x + leftWidth + GAP, middleY, rightWidth, middleHeight), context);
    UiLayoutPass.layoutChild(
        news,
        UiRect.of(x, middleY + middleHeight + GAP, width, Math.max(200, newsHeight)),
        context);
  }

  private void layoutNarrow(int x, int y, int width, UiTextMeasureContext context) {
    int metricsHeight =
        metrics
            .measure(MeasureSpec.exactly(Math.max(1, width - 4)), MeasureSpec.unspecified())
            .height();
    UiLayoutPass.layoutChild(metrics, UiRect.of(x, y, width, metricsHeight), context);
    int cursor = y + metricsHeight + GAP;
    int signalHeight = signal.preferredHeight(width);
    UiLayoutPass.layoutChild(signal, UiRect.of(x, cursor, width, signalHeight), context);
    cursor += signalHeight + GAP;
    int coverageHeight = coverage.preferredHeight(width);
    UiLayoutPass.layoutChild(coverage, UiRect.of(x, cursor, width, coverageHeight), context);
    cursor += coverageHeight + GAP;
    int newsHeight = news.preferredHeight(width);
    UiLayoutPass.layoutChild(news, UiRect.of(x, cursor, width, newsHeight), context);
  }

  private static final class ProgressLineNode extends UiContainer {
    private static final int HEIGHT = 34;
    private final CompanyResearchContentV1.ProgressItemV1 item;
    private final Text label;
    private final Text value;

    private ProgressLineNode(CompanyResearchContentV1.ProgressItemV1 item) {
      super(UiStyle.of().fillWidth(true).height(HEIGHT));
      this.item = Objects.requireNonNull(item, "item");
      UiTheme.Colors colors = UiTheme.defaults().colors();
      label =
          new Text(
              UiStyle.weight(0.62f).fillHeight(true),
              item.label(),
              UiTextStyle.singleLine("default12", 12).ellipsize(true),
              colors.mutedText(),
              1f);
      value =
          new Text(
              UiStyle.weight(0.38f).fillHeight(true),
              item.value(),
              UiTextStyle.singleLine("default12bold", 12)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              item.tone().argb(colors),
              1f);
      addChild(label);
      addChild(value);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
    }

    @Override
    public MeasureResult measure(
        MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
      int width =
          widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED ? 240 : Math.max(1, widthSpec.size());
      return UiSizing.resolve(style(), widthSpec, heightSpec, width, HEIGHT);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int valueWidth = Math.min(110, Math.max(58, Math.round(assignedBounds.width() * 0.34f)));
      int labelWidth = Math.max(1, Math.round(assignedBounds.width()) - valueWidth - 6);
      UiLayoutPass.layoutChild(
          label, UiRect.of(assignedBounds.x(), assignedBounds.y(), labelWidth, 18), context);
      UiLayoutPass.layoutChild(
          value,
          UiRect.of(assignedBounds.x() + labelWidth + 6, assignedBounds.y(), valueWidth, 18),
          context);
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      UiRect track = UiRect.of(bounds().x(), bounds().y() + 24f, bounds().width(), 7f);
      UiRoundedGlassPaintV1.fillArmor(context, track, colors.rail(), 1f, 3.5f);
      float fill = Math.max(3f, track.width() * item.progress());
      UiRoundedGlassPaintV1.fillArmor(
          context,
          UiRect.of(track.x(), track.y(), Math.min(track.width(), fill), track.height()),
          item.tone().argb(colors),
          0.92f,
          3.5f);
      super.paint(context);
    }
  }

  /**
   * 季度快照的一行三列表格节点。
   *
   * <p>周期、真实经营结果和环比分别保留文本，不再归一化成同高柱体。金额列右对齐便于纵向比较数量级， 环比色只由该行方向 tone 决定；行本身不响应点击，季度简报仍通过新闻/报告入口查看。
   */
  private static final class QuarterLineNode extends UiContainer {
    private static final int HEIGHT = 26;
    private final Text period;
    private final Text result;
    private final Text change;
    private final UiTheme.Colors colors;

    private QuarterLineNode(CompanyResearchContentV1.QuarterRowV1 row) {
      super(UiStyle.of().fillWidth(true).height(HEIGHT));
      colors = UiTheme.defaults().colors();
      period =
          new Text(
              UiStyle.of().fillHeight(true),
              row.period(),
              UiTextStyle.singleLine("default12", 12).ellipsize(true),
              colors.mutedText(),
              1f);
      result =
          new Text(
              UiStyle.of().fillHeight(true),
              row.result(),
              UiTextStyle.singleLine("default12bold", 12)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              colors.text(),
              1f);
      change =
          new Text(
              UiStyle.of().fillHeight(true),
              row.change(),
              UiTextStyle.singleLine("default12bold", 12)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              row.tone().argb(colors),
              1f);
      addChild(period);
      addChild(result);
      addChild(change);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
    }

    @Override
    public MeasureResult measure(
        MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
      int width =
          widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED ? 320 : Math.max(1, widthSpec.size());
      return UiSizing.resolve(style(), widthSpec, heightSpec, width, HEIGHT);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int width = Math.max(1, Math.round(assignedBounds.width()));
      int periodWidth = Math.max(48, Math.round(width * 0.28f));
      int changeWidth = Math.max(48, Math.round(width * 0.26f));
      int resultWidth = Math.max(1, width - periodWidth - changeWidth);
      UiLayoutPass.layoutChild(
          period,
          UiRect.of(assignedBounds.x(), assignedBounds.y(), Math.max(1, periodWidth - 6), 18f),
          context);
      UiLayoutPass.layoutChild(
          result,
          UiRect.of(
              assignedBounds.x() + periodWidth,
              assignedBounds.y(),
              Math.max(1, resultWidth - 6),
              18f),
          context);
      UiLayoutPass.layoutChild(
          change,
          UiRect.of(
              assignedBounds.x() + periodWidth + resultWidth, assignedBounds.y(), changeWidth, 18f),
          context);
    }

    @Override
    public void paint(UiRenderContext context) {
      if (bounds().isPositive()) {
        context.fill(
            UiRect.of(bounds().x(), bounds().bottom() - 1f, bounds().width(), 1f),
            colors.border(),
            0.18f);
      }
      super.paint(context);
    }
  }

  private static final class SignalPanelNode extends UiContainer {
    private final CompanyResearchContentV1.SignalPanelV1 content;
    private final Text title;
    private final UiPillV1 stance;
    private final SignalBalanceViewV1 balance;
    private final Text bullish;
    private final Text bearish;
    private final List<ProgressLineNode> drivers;
    private final Text quartersTitle;
    private final List<QuarterLineNode> quarters;
    private final Text footnote;

    private SignalPanelNode(CompanyResearchContentV1.SignalPanelV1 content) {
      super(UiStyle.of().fillWidth(true));
      this.content = Objects.requireNonNull(content, "signal content");
      UiTheme.Colors colors = UiTheme.defaults().colors();
      title =
          new Text(
              UiStyle.weight(1f).fillHeight(true),
              content.title(),
              UiTextStyle.singleLine("insignia15LTaa", 15).ellipsize(true),
              colors.text(),
              1f);
      stance =
          new UiPillV1(
              content.stanceLabel(),
              content.stanceTone().argb(colors),
              false,
              UiPillV1.DEFAULT_HEIGHT);
      balance = new SignalBalanceViewV1(content.balance());
      bullish =
          new Text(
              UiStyle.of().fillHeight(true),
              content.bullishText(),
              UiTextStyle.singleLine("default12bold", 12).ellipsize(true),
              colors.positive(),
              1f);
      bearish =
          new Text(
              UiStyle.of().fillHeight(true),
              content.bearishText(),
              UiTextStyle.singleLine("default12", 12)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              colors.negative(),
              1f);
      List<ProgressLineNode> createdDrivers = new ArrayList<ProgressLineNode>();
      for (CompanyResearchContentV1.ProgressItemV1 item : content.drivers()) {
        createdDrivers.add(new ProgressLineNode(item));
      }
      drivers = Collections.unmodifiableList(createdDrivers);
      quartersTitle =
          content.quarters().isEmpty()
              ? null
              : new Text(
                  UiStyle.of().fillWidth(true),
                  content.quartersTitle(),
                  UiTextStyle.singleLine("default12bold", 12).ellipsize(true),
                  colors.mutedText(),
                  1f);
      List<QuarterLineNode> createdQuarters = new ArrayList<QuarterLineNode>();
      for (CompanyResearchContentV1.QuarterRowV1 row : content.quarters()) {
        createdQuarters.add(new QuarterLineNode(row));
      }
      quarters = Collections.unmodifiableList(createdQuarters);
      footnote =
          new Text(
              UiStyle.of().fillWidth(true),
              content.footnote(),
              UiTextStyle.singleLine("default11", 11).wrap(true, 2).ellipsize(true),
              colors.mutedText(),
              0.94f);
      addChild(title);
      addChild(stance);
      addChild(balance);
      addChild(bullish);
      addChild(bearish);
      for (ProgressLineNode driver : drivers) {
        addChild(driver);
      }
      if (quartersTitle != null) {
        addChild(quartersTitle);
      }
      for (QuarterLineNode quarter : quarters) {
        addChild(quarter);
      }
      if (!content.footnote().isEmpty()) {
        addChild(footnote);
      }
    }

    private int preferredHeight(int width) {
      int base = 92 + drivers.size() * ProgressLineNode.HEIGHT;
      if (!quarters.isEmpty()) {
        base += 38 + quarters.size() * QuarterLineNode.HEIGHT;
      }
      if (!content.footnote().isEmpty()) {
        base += 24;
      }
      return Math.max(250, base);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
    }

    @Override
    public MeasureResult measure(
        MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
      int width =
          widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED ? 460 : Math.max(1, widthSpec.size());
      return UiSizing.resolve(style(), widthSpec, heightSpec, width, preferredHeight(width));
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int x = Math.round(assignedBounds.x()) + PANEL_PADDING;
      int y = Math.round(assignedBounds.y()) + PANEL_PADDING;
      int w = Math.max(1, Math.round(assignedBounds.width()) - PANEL_PADDING * 2);
      int pillWidth =
          Math.max(
              50,
              Math.min(
                  92,
                  stance
                      .measure(
                          MeasureSpec.unspecified(),
                          MeasureSpec.exactly(UiPillV1.DEFAULT_HEIGHT),
                          context)
                      .width()));
      UiLayoutPass.layoutChild(title, UiRect.of(x, y, Math.max(1, w - pillWidth - 8), 22), context);
      UiLayoutPass.layoutChild(
          stance, UiRect.of(x + w - pillWidth, y, pillWidth, UiPillV1.DEFAULT_HEIGHT), context);
      UiLayoutPass.layoutChild(balance, UiRect.of(x, y + 30, w, 16), context);
      int labelW = Math.max(1, w / 2 - 3);
      UiLayoutPass.layoutChild(bullish, UiRect.of(x, y + 48, labelW, 18), context);
      UiLayoutPass.layoutChild(bearish, UiRect.of(x + labelW + 6, y + 48, labelW, 18), context);
      int cursor = y + 70;
      for (ProgressLineNode driver : drivers) {
        UiLayoutPass.layoutChild(driver, UiRect.of(x, cursor, w, ProgressLineNode.HEIGHT), context);
        cursor += ProgressLineNode.HEIGHT;
      }
      if (!quarters.isEmpty()) {
        cursor += 8;
        UiLayoutPass.layoutChild(quartersTitle, UiRect.of(x, cursor, w, 20), context);
        cursor += 26;
        for (QuarterLineNode quarter : quarters) {
          UiLayoutPass.layoutChild(
              quarter, UiRect.of(x, cursor, w, QuarterLineNode.HEIGHT), context);
          cursor += QuarterLineNode.HEIGHT;
        }
      }
      if (!content.footnote().isEmpty()) {
        UiLayoutPass.layoutChild(
            footnote,
            UiRect.of(x, Math.max(cursor, Math.round(assignedBounds.bottom()) - 24), w, 18),
            context);
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      paintPanel(context, bounds(), context.theme().colors().surface());
      super.paint(context);
    }
  }

  private static final class CoveragePanelNode extends UiContainer {
    private final CompanyResearchContentV1.CoveragePanelV1 content;
    private final Text title;
    private final Text coverageValue;
    private final List<Text> statLabels;
    private final List<Text> statValues;
    private final Text supplyTitle;
    private final Text supplyText;
    private final Text marketsTitle;
    private final List<UiPillV1> marketPills;
    private final Text sourcesTitle;
    private final List<ProgressLineNode> sourceRows;

    private CoveragePanelNode(CompanyResearchContentV1.CoveragePanelV1 content) {
      super(UiStyle.of().fillWidth(true));
      this.content = Objects.requireNonNull(content, "coverage content");
      UiTheme.Colors colors = UiTheme.defaults().colors();
      title =
          new Text(
              UiStyle.weight(1f).fillHeight(true),
              content.title(),
              UiTextStyle.singleLine("insignia15LTaa", 15).ellipsize(true),
              colors.text(),
              1f);
      coverageValue =
          new Text(
              UiStyle.of().fillHeight(true),
              content.coverageValue(),
              UiTextStyle.singleLine("default12bold", 19)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              colors.focus(),
              1f);
      List<Text> labels = new ArrayList<Text>();
      List<Text> values = new ArrayList<Text>();
      for (CompanyResearchContentV1.StatV1 stat : content.stats()) {
        labels.add(
            new Text(
                UiStyle.of().fillHeight(true),
                stat.label(),
                UiTextStyle.singleLine("default11", 11).ellipsize(true),
                colors.mutedText(),
                1f));
        values.add(
            new Text(
                UiStyle.of().fillHeight(true),
                stat.value(),
                UiTextStyle.singleLine("default12bold", 17).ellipsize(true),
                stat.tone().argb(colors),
                1f));
      }
      statLabels = Collections.unmodifiableList(labels);
      statValues = Collections.unmodifiableList(values);
      supplyTitle =
          new Text(
              UiStyle.of().fillWidth(true),
              content.supplyTitle(),
              UiTextStyle.singleLine("default11", 11).ellipsize(true),
              colors.mutedText(),
              1f);
      supplyText =
          new Text(
              UiStyle.of().fillWidth(true),
              content.supplyText(),
              UiTextStyle.singleLine("default12", 12).wrap(true, 2).ellipsize(true),
              colors.text(),
              1f);
      marketsTitle =
          new Text(
              UiStyle.of().fillWidth(true),
              content.marketsTitle(),
              UiTextStyle.singleLine("default11", 11).ellipsize(true),
              colors.mutedText(),
              1f);
      List<UiPillV1> createdPills = new ArrayList<UiPillV1>();
      for (String market : content.marketLabels()) {
        createdPills.add(new UiPillV1(market, colors.focus(), false, UiPillV1.DEFAULT_HEIGHT));
      }
      marketPills = Collections.unmodifiableList(createdPills);
      sourcesTitle =
          new Text(
              UiStyle.of().fillWidth(true),
              content.sourcesTitle(),
              UiTextStyle.singleLine("default12bold", 12).ellipsize(true),
              colors.mutedText(),
              1f);
      List<ProgressLineNode> rows = new ArrayList<ProgressLineNode>();
      for (CompanyResearchContentV1.ProgressItemV1 row : content.sourcesRows()) {
        rows.add(new ProgressLineNode(row));
      }
      sourceRows = Collections.unmodifiableList(rows);
      addChild(title);
      addChild(coverageValue);
      for (int index = 0; index < statLabels.size(); index++) {
        addChild(statLabels.get(index));
        addChild(statValues.get(index));
      }
      if (!content.supplyTitle().isEmpty()) {
        addChild(supplyTitle);
      }
      if (!content.supplyText().isEmpty()) {
        addChild(supplyText);
      }
      if (!content.marketsTitle().isEmpty()) {
        addChild(marketsTitle);
      }
      for (UiPillV1 pill : marketPills) {
        addChild(pill);
      }
      if (!content.sourcesTitle().isEmpty()) {
        addChild(sourcesTitle);
      }
      for (ProgressLineNode row : sourceRows) {
        addChild(row);
      }
    }

    private int preferredHeight(int width) {
      int base = 164;
      if (!content.supplyText().isEmpty()) {
        base += 40;
      }
      if (!content.marketLabels().isEmpty()) {
        base += Math.max(1, (content.marketLabels().size() + 1) / 2) * 32 + 8;
      }
      base += sourceRows.size() * ProgressLineNode.HEIGHT + 26;
      return Math.max(250, base);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
    }

    @Override
    public MeasureResult measure(
        MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
      int width =
          widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED ? 260 : Math.max(1, widthSpec.size());
      return UiSizing.resolve(style(), widthSpec, heightSpec, width, preferredHeight(width));
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int x = Math.round(assignedBounds.x()) + PANEL_PADDING;
      int y = Math.round(assignedBounds.y()) + PANEL_PADDING;
      int w = Math.max(1, Math.round(assignedBounds.width()) - PANEL_PADDING * 2);
      int coverageW = Math.min(88, Math.max(58, w / 3));
      UiLayoutPass.layoutChild(title, UiRect.of(x, y, Math.max(1, w - coverageW - 6), 22), context);
      UiLayoutPass.layoutChild(
          coverageValue, UiRect.of(x + w - coverageW, y, coverageW, 24), context);
      int cursor = y + 48;
      int statCols = Math.max(1, statLabels.size());
      int statWidth = Math.max(1, w / statCols);
      for (int index = 0; index < statLabels.size(); index++) {
        int statX = x + index * statWidth;
        UiLayoutPass.layoutChild(
            statLabels.get(index), UiRect.of(statX, cursor, statWidth - 6, 16), context);
        UiLayoutPass.layoutChild(
            statValues.get(index), UiRect.of(statX, cursor + 16, statWidth - 6, 24), context);
      }
      cursor += 48;
      if (!content.supplyTitle().isEmpty()) {
        UiLayoutPass.layoutChild(supplyTitle, UiRect.of(x, cursor, w, 16), context);
        cursor += 17;
      }
      if (!content.supplyText().isEmpty()) {
        UiLayoutPass.layoutChild(supplyText, UiRect.of(x, cursor, w, 34), context);
        cursor += 38;
      }
      if (!content.marketsTitle().isEmpty()) {
        UiLayoutPass.layoutChild(marketsTitle, UiRect.of(x, cursor, w, 16), context);
        cursor += 18;
      }
      int pillGap = 6;
      int pillColumns = Math.min(2, Math.max(1, marketPills.size()));
      int pillWidth = marketPills.isEmpty() ? 0 : Math.max(72, (w - pillGap) / pillColumns);
      // 来源/市场胶囊最多两列排列，不再把三项硬挤成一行。旧布局在右栏宽度下会把
      // “1/1 个来源”截成半截，而且与左侧“项目/内容”标题产生拥挤的视觉接缝。
      for (int index = 0; index < marketPills.size(); index++) {
        int column = index % 2;
        int row = index / 2;
        boolean lastOdd = column == 0 && index == marketPills.size() - 1;
        UiLayoutPass.layoutChild(
            marketPills.get(index),
            UiRect.of(
                x + column * (pillWidth + pillGap), cursor + row * 32, lastOdd ? w : pillWidth, 26),
            context);
      }
      if (!marketPills.isEmpty()) {
        cursor += Math.max(1, (marketPills.size() + 1) / 2) * 32;
      }
      if (!content.sourcesTitle().isEmpty()) {
        UiLayoutPass.layoutChild(sourcesTitle, UiRect.of(x, cursor + 4, w, 20), context);
        cursor += 26;
      }
      for (ProgressLineNode row : sourceRows) {
        UiLayoutPass.layoutChild(row, UiRect.of(x, cursor, w, ProgressLineNode.HEIGHT), context);
        cursor += ProgressLineNode.HEIGHT;
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      UiTheme.Colors colors = context.theme().colors();
      paintPanel(context, bounds(), colors.surfaceAlternate());
      if (!bounds().isPositive()) {
        return;
      }
      int x = Math.round(bounds().x()) + PANEL_PADDING;
      int y = Math.round(bounds().y()) + PANEL_PADDING;
      int w = Math.max(1, Math.round(bounds().width()) - PANEL_PADDING * 2);
      UiRect track = UiRect.of(x, y + 32f, w, 8f);
      UiRoundedGlassPaintV1.fillArmor(context, track, colors.rail(), 1f, 4f);
      float fill = Math.max(4f, track.width() * content.coverageProgress());
      UiRoundedGlassPaintV1.fillArmor(
          context,
          UiRect.of(track.x(), track.y(), Math.min(track.width(), fill), track.height()),
          colors.focus(),
          0.92f,
          4f);
      super.paint(context);
    }
  }

  private static final class NewsStripNode extends UiContainer {
    private final CompanyResearchContentV1.NewsFeedBlockV1 content;
    private final Text title;
    private final Button viewAll;
    private final List<CompanyNewsCardViewV1> cards;
    private final int cardCount;

    private NewsStripNode(CompanyResearchContentV1.NewsFeedBlockV1 content) {
      super(UiStyle.of().fillWidth(true));
      this.content = Objects.requireNonNull(content, "news content");
      UiTheme.Colors colors = UiTheme.defaults().colors();
      title =
          new Text(
              UiStyle.weight(1f).fillHeight(true),
              content.title(),
              UiTextStyle.singleLine("insignia15LTaa", 15).ellipsize(true),
              colors.text(),
              1f);
      viewAll =
          new Button(
              UiStyle.of().fillHeight(true).padding(3),
              content.viewAllLabel(),
              UiTextStyle.singleLine("insignia15LTaa", 12)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              colors.focus(),
              ignored -> {
                content.viewAllAction().run();
                return true;
              },
              false);
      viewAll.setEnabled(content.hasViewAllAction());
      UiProductionDataChainV1.bindControl(viewAll, "@company-news-view-all");
      List<CompanyNewsCardViewV1> created = new ArrayList<CompanyNewsCardViewV1>();
      int maximum = Math.min(3, content.cards().size());
      for (int index = 0; index < maximum; index++) {
        CompanyNewsCardViewV1 card = new CompanyNewsCardViewV1(content.cards().get(index), true);
        created.add(card);
        addChild(card);
      }
      cards = Collections.unmodifiableList(created);
      cardCount = maximum;
      addChild(title);
      if (content.hasViewAllAction()) {
        addChild(viewAll);
      }
    }

    List<UiNode> focusTargets() {
      List<UiNode> targets = new ArrayList<UiNode>();
      if (content.hasViewAllAction()) {
        targets.add(viewAll);
      }
      for (CompanyNewsCardViewV1 card : cards) {
        targets.add(card.actionButton());
      }
      return targets;
    }

    private Button actionButtonForRow(String rowId) {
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

    private int preferredHeight(int width) {
      return 44 + Math.max(1, cardCount) * (CompanyNewsCardViewV1.COMPACT_HEIGHT + 7) + 8;
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
    }

    @Override
    public MeasureResult measure(
        MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
      int width =
          widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED ? 700 : Math.max(1, widthSpec.size());
      return UiSizing.resolve(style(), widthSpec, heightSpec, width, preferredHeight(width));
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int x = Math.round(assignedBounds.x()) + PANEL_PADDING;
      int y = Math.round(assignedBounds.y()) + PANEL_PADDING;
      int w = Math.max(1, Math.round(assignedBounds.width()) - PANEL_PADDING * 2);
      int actionWidth = content.hasViewAllAction() ? Math.min(110, Math.max(76, w / 5)) : 0;
      UiLayoutPass.layoutChild(
          title, UiRect.of(x, y, Math.max(1, w - actionWidth - 8), 22), context);
      if (content.hasViewAllAction()) {
        UiLayoutPass.layoutChild(
            viewAll, UiRect.of(x + w - actionWidth, y, actionWidth, 22), context);
      }
      int cursor = y + 30;
      for (CompanyNewsCardViewV1 card : cards) {
        UiLayoutPass.layoutChild(
            card, UiRect.of(x, cursor, w, CompanyNewsCardViewV1.COMPACT_HEIGHT), context);
        cursor += CompanyNewsCardViewV1.COMPACT_HEIGHT + 7;
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      paintPanel(context, bounds(), context.theme().colors().surface());
      super.paint(context);
    }
  }

  private static void paintPanel(UiRenderContext context, UiRect bounds, int fill) {
    if (!bounds.isPositive()) {
      return;
    }
    // 总览区的分组卡共享实体装甲边缘；厚度来自真实实心环带而非贴在表面上的描边。
    UiRoundedGlassPaintV1.fillPanel(context, bounds, fill, 1f, PANEL_RADIUS);
  }
}
