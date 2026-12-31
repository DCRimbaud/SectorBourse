/*
 * 职责：把 AccountDashboardContentV1 排成 v0.10.0 账户仪表盘，并提供真实筛选、行选择、滚动与页签输入。
 * 数据流：固定视口 + 已格式化内容输出指标、风险、持仓、资产构成、保证金与账户动态 retained 子树。
 * 不变量：各卡区域互不重叠；持仓与活动区各只有一个滚动 owner；每个可见控件都接入真实动作。
 * 边界：不读取账户/市场模型，不计算业务结果；只消费内容并在当前主题下绘制。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 账户主工作区的生产 retained 仪表盘。 */
public final class AccountDashboardViewV1 extends UiContainer implements RetainedPageViewV1 {
  private static final int PADDING = 8;
  private static final int GAP = 10;
  private static final int CARD_RADIUS = 12;
  private final int width;
  private final int height;
  private final MetricStripView metricStrip;
  private final RiskStripView riskStrip;
  private final PositionsPanelView positionsPanel;
  private final AllocationPanelView allocationPanel;
  private final MarginPanelView marginPanel;
  private final AccountActivityPanelViewV1 activityPanel;
  private final List<UiNode> focusTargets;

  public AccountDashboardViewV1(int width, int height, AccountDashboardContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("account dashboard requires positive size");
    }
    AccountDashboardContentV1 checked = Objects.requireNonNull(content, "content");
    this.width = width;
    this.height = height;
    UiProductionDataChainV1.bindField(this, "account.summary");
    UiProductionDataChainV1.bindField(this, "account.positions");
    UiProductionDataChainV1.bindField(this, "account.ledger");
    UiProductionDataChainV1.bindField(this, "account.fills");
    UiProductionDataChainV1.bindField(this, "account.calendar");
    UiProductionDataChainV1.bindField(this, "account.activity.rows");
    UiProductionDataChainV1.bindField(this, "account.activity.mode");
    // 活动列表按页裁切，视口契约必须同时登记总行数与当前可见行数；否则清单门禁无法区分
    // 合法分页和静默截断，后续新增页面也会继承这个缺口。
    UiProductionDataChainV1.bindField(this, "account.activity.total_count");
    UiProductionDataChainV1.bindField(this, "account.activity.visible_count");
    UiProductionDataChainV1.bindField(this, "risk.summary");
    // 账户动态中的风险事件页签消费同一风险时间线；旧只读页绑定过该字段，迁移到专用仪表盘后
    // 必须继续登记，否则清单只看到风险摘要而看不到时间线数据链。
    UiProductionDataChainV1.bindField(this, "risk.timeline");
    UiProductionDataChainV1.bindField(this, "risk.timeline.total_count");
    UiProductionDataChainV1.bindField(this, "risk.timeline.visible_count");

    metricStrip = new MetricStripView(Math.max(1, width - PADDING * 2), checked.metrics());
    riskStrip = new RiskStripView(Math.max(1, width - PADDING * 2), checked.risk());
    positionsPanel = new PositionsPanelView(checked.positions());
    allocationPanel = new AllocationPanelView(Math.max(1, width / 3), checked.allocation());
    marginPanel = new MarginPanelView(Math.max(1, width / 3), checked.margin());
    activityPanel = new AccountActivityPanelViewV1(checked.activity());
    addChild(metricStrip);
    addChild(riskStrip);
    addChild(positionsPanel);
    addChild(allocationPanel);
    addChild(marginPanel);
    addChild(activityPanel);

    List<UiNode> targets = new ArrayList<UiNode>();
    targets.addAll(positionsPanel.focusTargets());
    targets.addAll(activityPanel.focusTargets());
    focusTargets = Collections.unmodifiableList(targets);
  }

  @Override
  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  @Override
  public UiRect portholeBounds() {
    return UiRect.EMPTY;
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
    int viewWidth = Math.max(1, Math.round(assignedBounds.width()));
    int viewHeight = Math.max(1, Math.round(assignedBounds.height()));
    int innerWidth = Math.max(1, viewWidth - PADDING * 2);
    int innerHeight = Math.max(1, viewHeight - PADDING * 2);

    int metricHeight =
        Math.round(AccountDashboardUiSupportV1.clamp(innerHeight * 0.125f, 78f, 104f));
    int riskHeight = Math.round(AccountDashboardUiSupportV1.clamp(innerHeight * 0.105f, 74f, 90f));
    int activityHeight =
        Math.round(AccountDashboardUiSupportV1.clamp(innerHeight * 0.25f, 150f, 218f));
    int middleMinimum = viewHeight < 720 ? 150 : 210;
    int middleHeight =
        Math.max(middleMinimum, innerHeight - metricHeight - riskHeight - activityHeight - GAP * 3);
    if (middleMinimum + metricHeight + riskHeight + activityHeight + GAP * 3 > innerHeight) {
      // 小视口下先压缩非核心卡片高度，保留标题、输入行和滚动区，不用重叠掩盖溢出。
      int deficit =
          middleMinimum + metricHeight + riskHeight + activityHeight + GAP * 3 - innerHeight;
      int takeActivity = Math.min(deficit, Math.max(0, activityHeight - 130));
      activityHeight -= takeActivity;
      deficit -= takeActivity;
      int takeRisk = Math.min(deficit, Math.max(0, riskHeight - 64));
      riskHeight -= takeRisk;
      deficit -= takeRisk;
      metricHeight = Math.max(66, metricHeight - deficit);
      middleHeight =
          Math.max(70, innerHeight - metricHeight - riskHeight - activityHeight - GAP * 3);
    }

    int metricY = PADDING;
    int riskY = metricY + metricHeight + GAP;
    int middleY = riskY + riskHeight + GAP;
    int activityY = middleY + middleHeight + GAP;

    int leftWidth =
        Math.max(
            Math.min(480, Math.max(280, innerWidth - GAP - 190)),
            Math.round((innerWidth - GAP) * 0.68f));
    leftWidth = Math.min(leftWidth, Math.max(240, innerWidth - GAP - 180));
    int rightWidth = Math.max(1, innerWidth - GAP - leftWidth);
    int sideHeight = Math.max(80, (middleHeight - GAP) / 2);
    int rightX = PADDING + leftWidth + GAP;

    UiLayoutPass.layoutChild(
        metricStrip, UiRect.of(PADDING, metricY, innerWidth, metricHeight), context);
    UiLayoutPass.layoutChild(riskStrip, UiRect.of(PADDING, riskY, innerWidth, riskHeight), context);
    UiLayoutPass.layoutChild(
        positionsPanel, UiRect.of(PADDING, middleY, leftWidth, middleHeight), context);
    UiLayoutPass.layoutChild(
        allocationPanel, UiRect.of(rightX, middleY, rightWidth, sideHeight), context);
    UiLayoutPass.layoutChild(
        marginPanel,
        UiRect.of(
            rightX,
            middleY + sideHeight + GAP,
            rightWidth,
            Math.max(1, middleHeight - sideHeight - GAP)),
        context);
    UiLayoutPass.layoutChild(
        activityPanel,
        UiRect.of(PADDING, activityY, innerWidth, Math.max(110, viewHeight - PADDING - activityY)),
        context);
  }

  private static final class MetricStripView extends UiNode {
    private static final int INNER_GAP = 8;
    private static final float MIN_SPARKLINE_CARD_WIDTH = 210f;
    private static final float MIN_SPARKLINE_WIDTH = 84f;
    private static final float MAX_SPARKLINE_WIDTH = 136f;
    private final int preferredWidth;
    private final List<AccountDashboardContentV1.MetricV1> metrics;
    private final AccountDashboardUiSupportV1.PreparedText[] labels =
        new AccountDashboardUiSupportV1.PreparedText[4];
    private final AccountDashboardUiSupportV1.PreparedText[] values =
        new AccountDashboardUiSupportV1.PreparedText[4];
    private final AccountDashboardUiSupportV1.PreparedText[] captions =
        new AccountDashboardUiSupportV1.PreparedText[4];
    private final AccountDashboardUiSupportV1.PreparedText[] notes =
        new AccountDashboardUiSupportV1.PreparedText[4];
    private final float[][] normalizedSparklines = new float[4][];
    private final UiRect[] sparklineBounds = {
      UiRect.EMPTY, UiRect.EMPTY, UiRect.EMPTY, UiRect.EMPTY
    };
    private final List<List<UiRenderContext.LineSegment>> sparklineSegments =
        new ArrayList<List<UiRenderContext.LineSegment>>(4);

    MetricStripView(int preferredWidth, List<AccountDashboardContentV1.MetricV1> metrics) {
      super(UiStyle.of().fillWidth(true));
      this.preferredWidth = preferredWidth;
      this.metrics = metrics;
      for (int index = 0; index < 4; index++) {
        AccountDashboardContentV1.MetricV1 metric = metrics.get(index);
        labels[index] = AccountDashboardUiSupportV1.left(metric.label(), "default", 14);
        values[index] = AccountDashboardUiSupportV1.left(metric.value(), "insignia15LTaa", 28);
        captions[index] = AccountDashboardUiSupportV1.left(metric.caption(), "default", 14);
        notes[index] = AccountDashboardUiSupportV1.right(metric.visualNote(), "default", 12);
        normalizedSparklines[index] = MetricStripViewV1.normalizeSparkline(metric.sparkline());
        sparklineSegments.add(Collections.<UiRenderContext.LineSegment>emptyList());
      }
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, preferredWidth, 94);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      float tileWidth = tileWidth(assignedBounds.width());
      for (int index = 0; index < 4; index++) {
        UiRect card =
            UiRect.of(
                assignedBounds.x() + index * (tileWidth + INNER_GAP),
                assignedBounds.y(),
                tileWidth,
                assignedBounds.height());
        boolean canDrawSparkline =
            metrics.get(index).visual() == AccountDashboardContentV1.MetricVisualV1.SPARKLINE
                && normalizedSparklines[index].length > 0
                && tileWidth >= MIN_SPARKLINE_CARD_WIDTH;
        float sparkWidth =
            canDrawSparkline
                ? Math.max(MIN_SPARKLINE_WIDTH, Math.min(MAX_SPARKLINE_WIDTH, tileWidth * 0.42f))
                : 0f;
        float visualReserve =
            sparkWidth > 0f
                ? sparkWidth
                : metrics.get(index).visual() == AccountDashboardContentV1.MetricVisualV1.SEGMENTS
                    ? 72f
                    : 0f;
        int textWidth =
            Math.max(
                24, Math.round(tileWidth - 28f - (visualReserve > 0f ? visualReserve + 8f : 0f)));
        labels[index].layout(textWidth, context);
        values[index].layout(textWidth, context);
        captions[index].layout(textWidth, context);
        notes[index].layout(72, context);
        if (canDrawSparkline) {
          UiRect slot = UiRect.of(card.right() - 14f - sparkWidth, card.y() + 24f, sparkWidth, 30f);
          sparklineBounds[index] = slot;
          sparklineSegments.set(
              index, MetricStripViewV1.buildSparklineSegments(normalizedSparklines[index], slot));
        } else {
          sparklineBounds[index] = UiRect.EMPTY;
          sparklineSegments.set(index, Collections.<UiRenderContext.LineSegment>emptyList());
        }
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      float tileWidth = tileWidth(bounds().width());
      for (int index = 0; index < 4; index++) {
        AccountDashboardContentV1.MetricV1 metric = metrics.get(index);
        UiRect card =
            UiRect.of(
                bounds().x() + index * (tileWidth + INNER_GAP),
                bounds().y(),
                tileWidth,
                bounds().height());
        AccountDashboardUiSupportV1.paintPanel(context, card, CARD_RADIUS, index == 0);
        float sparkWidth =
            sparklineBounds[index].isPositive() ? sparklineBounds[index].width() : 0f;
        float visualReserve =
            sparkWidth > 0f
                ? sparkWidth
                : metric.visual() == AccountDashboardContentV1.MetricVisualV1.SEGMENTS ? 72f : 0f;
        int textWidth =
            Math.max(
                24, Math.round(tileWidth - 28f - (visualReserve > 0f ? visualReserve + 8f : 0f)));
        labels[index].draw(
            context, card.x() + 14f, card.y() + 8f, textWidth, 18f, colors.mutedText(), 1f);
        values[index].draw(
            context,
            card.x() + 14f,
            card.y() + 25f,
            textWidth,
            32f,
            metric.valueTone().argb(colors),
            1f);
        captions[index].draw(
            context,
            card.x() + 14f,
            card.bottom() - 23f,
            textWidth,
            18f,
            metric.captionTone().argb(colors),
            1f);
        paintVisual(context, index, metric, card, colors);
      }
    }

    private void paintVisual(
        UiRenderContext context,
        int index,
        AccountDashboardContentV1.MetricV1 metric,
        UiRect card,
        UiTheme.Colors colors) {
      float visualX = card.right() - 14f - 72f;
      switch (metric.visual()) {
        case SPARKLINE:
          paintSparkline(context, index, metric, colors);
          break;
        case SEGMENTS:
          UiRect track = UiRect.of(visualX, card.y() + 32f, 72f, 9f);
          AccountDashboardUiSupportV1.paintSegmentedProgress(context, track, metric.segments());
          int noteIndex =
              metric == metrics.get(0)
                  ? 0
                  : metric == metrics.get(1) ? 1 : metric == metrics.get(2) ? 2 : 3;
          notes[noteIndex].draw(context, visualX, card.y() + 44f, 72f, 16f, colors.mutedText(), 1f);
          break;
        case NONE:
        default:
          break;
      }
    }

    /**
     * 复用指标条已验证的真实走势规则：至少 60 个日样本、相对波动大于 1.5%，先用等宽 时间桶均值压低单日噪声，再用双层 Chaikin 平滑，不把短序列拉成闪电，也不把平线
     * 放大成假趋势。线段在布局阶段缓存，paint 只读取列表与当前主题 token。
     */
    private void paintSparkline(
        UiRenderContext context,
        int index,
        AccountDashboardContentV1.MetricV1 metric,
        UiTheme.Colors colors) {
      List<UiRenderContext.LineSegment> segments = sparklineSegments.get(index);
      UiRect slot = sparklineBounds[index];
      if (segments.isEmpty() || !slot.isPositive()) {
        return;
      }
      float[] normalized = normalizedSparklines[index];
      float top = slot.y() + 5f;
      float bottom = Math.max(top + 1f, slot.bottom() - 5f);
      float lastY = bottom - normalized[normalized.length - 1] * (bottom - top);
      // 趋势颜色优先跟随涨跌/盈亏说明，再回退到数值语义；实际叠在卡片表面上绘制，
      // 因此再按卡片表面校正对比度，避免浅色主题用太浅的主色。
      int preferred =
          metric.captionTone() == UiSemanticToneV1.POSITIVE
                  || metric.captionTone() == UiSemanticToneV1.NEGATIVE
              ? metric.captionTone().argb(colors)
              : metric.valueTone().argb(colors);
      int color = colors.readableText(preferred, colors.surface());
      MetricStripViewV1.paintSparkline(context, segments, slot, lastY, color);
    }

    private static float tileWidth(float totalWidth) {
      return Math.max(1f, (totalWidth - INNER_GAP * 3f) / 4f);
    }
  }

  private static final class RiskStripView extends UiNode {
    private static final int INNER_GAP = 8;
    private final int preferredWidth;
    private final AccountDashboardContentV1.RiskV1 risk;
    private final AccountDashboardUiSupportV1.PreparedText statusLabel;
    private final AccountDashboardUiSupportV1.PreparedText statusValue;
    private final AccountDashboardUiSupportV1.PreparedText marginLabel;
    private final AccountDashboardUiSupportV1.PreparedText marginValue;
    private final AccountDashboardUiSupportV1.PreparedText gaugeLabel;
    private final AccountDashboardUiSupportV1.PreparedText liquidationLabel;
    private final AccountDashboardUiSupportV1.PreparedText maintenanceLabel;
    private final AccountDashboardUiSupportV1.PreparedText warningLabel;
    private final AccountDashboardUiSupportV1.PreparedText maximumLabel;
    private final AccountDashboardUiSupportV1.PreparedText maxBuyLabel;
    private final AccountDashboardUiSupportV1.PreparedText maxBuyValue;
    private final AccountDashboardUiSupportV1.PreparedText bufferLabel;
    private final AccountDashboardUiSupportV1.PreparedText bufferValue;
    private UiRect leftCard = UiRect.EMPTY;
    private UiRect gaugeCard = UiRect.EMPTY;
    private UiRect rightCard = UiRect.EMPTY;
    private UiRect gaugeBar = UiRect.EMPTY;

    RiskStripView(int preferredWidth, AccountDashboardContentV1.RiskV1 risk) {
      super(UiStyle.of().fillWidth(true));
      this.preferredWidth = preferredWidth;
      this.risk = risk;
      statusLabel = textLeft(risk.statusLabel());
      statusValue = textCenter(risk.statusValue());
      marginLabel = textLeft(risk.marginLabel());
      marginValue = AccountDashboardUiSupportV1.left(risk.marginValue(), "insignia15LTaa", 26);
      gaugeLabel = textLeft(risk.gaugeLabel());
      liquidationLabel = textLeft(risk.liquidationLabel());
      maintenanceLabel = textLeft(risk.maintenanceLabel());
      warningLabel = textLeft(risk.warningLabel());
      maximumLabel = textRight(risk.gaugeMaximumLabel());
      maxBuyLabel = textLeft(risk.maxBuyLabel());
      maxBuyValue = AccountDashboardUiSupportV1.right(risk.maxBuyValue(), "insignia15LTaa", 15);
      bufferLabel = textLeft(risk.bufferLabel());
      bufferValue = AccountDashboardUiSupportV1.right(risk.bufferValue(), "insignia15LTaa", 15);
    }

    private static AccountDashboardUiSupportV1.PreparedText textLeft(String value) {
      return AccountDashboardUiSupportV1.left(value, "default12", 13);
    }

    private static AccountDashboardUiSupportV1.PreparedText textRight(String value) {
      return AccountDashboardUiSupportV1.right(value, "default12", 13);
    }

    private static AccountDashboardUiSupportV1.PreparedText textCenter(String value) {
      return AccountDashboardUiSupportV1.center(value, "insignia15LTaa", 14);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, preferredWidth, 84);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      float width = assignedBounds.width();
      // 英文风险卡要同时放下 “Risk Status” 与 “Margin ratio”；170px 旧卡宽只能容纳中文四字标签。
      // 放大到 204px 起，并把余量优先留给风险/保证金读数，避免用省略号隐藏状态含义。
      float leftWidth = AccountDashboardUiSupportV1.clamp(width * 0.22f, 204f, 280f);
      float rightWidth = AccountDashboardUiSupportV1.clamp(width * 0.178f, 160f, 244f);
      float remaining = Math.max(1f, width - leftWidth - rightWidth - INNER_GAP * 2f);
      if (remaining < 180f && width > 360f) {
        float reduction = (180f - remaining) * 0.5f;
        leftWidth = Math.max(142f, leftWidth - reduction);
        rightWidth = Math.max(136f, rightWidth - reduction);
        remaining = Math.max(1f, width - leftWidth - rightWidth - INNER_GAP * 2f);
      }
      leftCard =
          UiRect.of(assignedBounds.x(), assignedBounds.y(), leftWidth, assignedBounds.height());
      gaugeCard =
          UiRect.of(
              leftCard.right() + INNER_GAP, assignedBounds.y(), remaining, assignedBounds.height());
      rightCard =
          UiRect.of(
              gaugeCard.right() + INNER_GAP,
              assignedBounds.y(),
              Math.max(1f, assignedBounds.right() - gaugeCard.right() - INNER_GAP),
              assignedBounds.height());
      gaugeBar =
          UiRect.of(
              gaugeCard.x() + 14f, gaugeCard.y() + 28f, Math.max(1f, gaugeCard.width() - 28f), 12f);
      // 左卡内部是“风险状态”和“保证金率”两列：两列宽度和起点必须共用同一公式，
      // 否则重排后绘制仍按旧 90px 起点，英文标签会被省略号截断或横向相交。
      int statusColumnWidth = Math.max(1, Math.round(statusColumnWidth(leftWidth)));
      statusLabel.layout(statusColumnWidth, context);
      statusValue.layout(64, context);
      int marginColumnWidth = Math.max(1, Math.round(marginColumnWidth(leftWidth)));
      marginLabel.layout(marginColumnWidth, context);
      marginValue.layout(marginColumnWidth, context);
      int gaugeTextWidth = Math.max(1, Math.round(gaugeCard.width() - 28));
      gaugeLabel.layout(Math.max(1, gaugeTextWidth - 54), context);
      maximumLabel.layout(48, context);
      int legendColumnWidth = Math.max(1, Math.round(gaugeTextWidth / 3f));
      liquidationLabel.layout(Math.max(1, legendColumnWidth - 14), context);
      maintenanceLabel.layout(Math.max(1, legendColumnWidth - 14), context);
      warningLabel.layout(Math.max(1, legendColumnWidth - 14), context);
      int rightText = Math.max(1, Math.round(rightCard.width() - 108));
      maxBuyLabel.layout(rightText, context);
      maxBuyValue.layout(Math.max(1, rightText - 8), context);
      bufferLabel.layout(rightText, context);
      bufferValue.layout(Math.max(1, rightText - 8), context);
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      AccountDashboardUiSupportV1.paintPanel(context, leftCard, CARD_RADIUS, true);
      AccountDashboardUiSupportV1.paintPanel(context, gaugeCard, CARD_RADIUS, false);
      AccountDashboardUiSupportV1.paintPanel(context, rightCard, CARD_RADIUS, true);
      paintLeft(context, colors);
      paintGauge(context, colors);
      paintRight(context, colors);
    }

    private void paintLeft(UiRenderContext context, UiTheme.Colors colors) {
      statusLabel.draw(
          context,
          leftCard.x() + 14f,
          leftCard.y() + 8f,
          statusColumnWidth(leftCard.width()),
          18f,
          colors.mutedText(),
          1f);
      UiRect chip = UiRect.of(leftCard.x() + 14f, leftCard.y() + 29f, 64f, 26f);
      AccountDashboardUiSupportV1.paintSoftChip(context, chip, risk.statusTone(), 8f);
      statusValue.draw(
          context,
          chip.x() + 4f,
          chip.y(),
          chip.width() - 8f,
          chip.height(),
          AccountDashboardUiSupportV1.softChipText(colors, risk.statusTone()),
          1f);
      float marginX = leftCard.x() + 14f + statusColumnWidth(leftCard.width()) + 8f;
      float marginWidth = marginColumnWidth(leftCard.width());
      marginLabel.draw(
          context, marginX, leftCard.y() + 8f, marginWidth, 18f, colors.mutedText(), 1f);
      marginValue.draw(
          context,
          marginX,
          leftCard.y() + 28f,
          marginWidth,
          30f,
          AccountDashboardUiSupportV1.toneText(
              colors, risk.statusTone(), AccountDashboardUiSupportV1.panelSurface(colors)),
          1f);
    }

    /** 左卡状态列按卡宽分配，宽度下限覆盖英文 Risk Status 的完整字宽。 */
    private static float statusColumnWidth(float cardWidth) {
      return AccountDashboardUiSupportV1.clamp(cardWidth * 0.42f, 76f, 102f);
    }

    /** 保证金列吃掉状态列与两侧安全边距之后的剩余宽度，测量和绘制共用避免双口径。 */
    private static float marginColumnWidth(float cardWidth) {
      return Math.max(1f, cardWidth - 14f - statusColumnWidth(cardWidth) - 8f - 12f);
    }

    private void paintGauge(UiRenderContext context, UiTheme.Colors colors) {
      float radius = gaugeBar.height() * 0.5f;
      UiRoundedGlassPaintV1.fillArmor(context, gaugeBar, colors.rail(), 1f, radius);
      UiRoundedGlassPaintV1.outlineArmor(context, gaugeBar, colors.border(), 0.58f, 1f, radius);
      float progress = AccountDashboardUiSupportV1.clamp(risk.gaugeProgress(), 0f, 1f);
      int progressFill =
          AccountDashboardUiSupportV1.semanticProgressFill(colors, risk.statusTone());
      if (progress > 0f) {
        // 当前风险比例用厚数据填充直接表达；轨道整条保持中性，避免把整个风险条涂满语义色。
        float fillWidth = Math.max(3f, gaugeBar.width() * progress);
        UiRect fill = UiRect.of(gaugeBar.x(), gaugeBar.y(), fillWidth, gaugeBar.height());
        UiRoundedGlassPaintV1.fillArmor(context, fill, progressFill, 0.96f, radius);
      }
      paintThreshold(context, colors, risk.liquidationProgress(), UiSemanticToneV1.NEGATIVE);
      paintThreshold(context, colors, risk.maintenanceProgress(), UiSemanticToneV1.WARNING);
      paintThreshold(context, colors, risk.warningProgress(), UiSemanticToneV1.WARNING);
      float markerX = gaugeBar.x() + gaugeBar.width() * progress;
      float markerY = gaugeBar.y() + gaugeBar.height() * 0.5f;
      // 当前值用“外圈主题底色 + 内芯状态色”的圆点覆盖在轨道上；文字和图例仍保留完整数值语义，
      // 颜色不是唯一信息来源。
      UiRoundedGlassPaintV1.fillCircle(context, markerX, markerY, 5.2f, colors.surface(), 1f);
      UiRoundedGlassPaintV1.fillCircle(context, markerX, markerY, 3.3f, progressFill, 1f);
      gaugeLabel.draw(
          context,
          gaugeCard.x() + 14f,
          gaugeCard.y() + 8f,
          Math.max(1f, gaugeCard.width() - 28f - 54f),
          16f,
          colors.mutedText(),
          1f);
      maximumLabel.draw(
          context,
          gaugeCard.right() - 14f - 48f,
          gaugeCard.y() + 8f,
          48f,
          16f,
          colors.mutedText(),
          1f);
      float labelY = gaugeCard.y() + 48f;
      float contentX = gaugeCard.x() + 14f;
      float contentWidth = Math.max(1f, gaugeCard.width() - 28f);
      float columnWidth = contentWidth / 3f;
      paintLegend(
          context,
          colors,
          liquidationLabel,
          contentX,
          labelY,
          columnWidth,
          UiSemanticToneV1.NEGATIVE);
      paintLegend(
          context,
          colors,
          maintenanceLabel,
          contentX + columnWidth,
          labelY,
          columnWidth,
          UiSemanticToneV1.WARNING);
      paintLegend(
          context,
          colors,
          warningLabel,
          contentX + columnWidth * 2f,
          labelY,
          columnWidth,
          UiSemanticToneV1.WARNING);
    }

    /**
     * 在真实政策阈值对应位置绘制刻度线，而不是把风险区间写死成固定百分比。
     *
     * <p>先画一圈主题底色隔离带，再画 2px 语义线，使它压在轨道填充上时仍能辨认；该线承载 强平、维持与预警阈值，属于数据标记，不参与命中也不做通用装饰。
     */
    private void paintThreshold(
        UiRenderContext context, UiTheme.Colors colors, float progress, UiSemanticToneV1 tone) {
      float x =
          gaugeBar.x() + gaugeBar.width() * AccountDashboardUiSupportV1.clamp(progress, 0f, 1f);
      int lineColor = AccountDashboardUiSupportV1.semanticProgressFill(colors, tone);
      context.drawLine(
          x, gaugeBar.y() - 2f, x, gaugeBar.bottom() + 2f, colors.surface(), 4f, 0.96f);
      context.drawLine(x, gaugeBar.y() - 2f, x, gaugeBar.bottom() + 2f, lineColor, 2f, 1f);
    }

    /** 绘制图例圆点与具备对比度修正的文字，图例与轨道刻度使用同一语义色角色。 */
    private void paintLegend(
        UiRenderContext context,
        UiTheme.Colors colors,
        AccountDashboardUiSupportV1.PreparedText label,
        float columnX,
        float labelY,
        float columnWidth,
        UiSemanticToneV1 tone) {
      int dotColor = AccountDashboardUiSupportV1.semanticProgressFill(colors, tone);
      UiRoundedGlassPaintV1.fillCircle(context, columnX + 4f, labelY + 8f, 3.2f, dotColor, 1f);
      int textColor =
          AccountDashboardUiSupportV1.toneText(
              colors, tone, AccountDashboardUiSupportV1.panelSurface(colors));
      label.draw(
          context, columnX + 13f, labelY, Math.max(1f, columnWidth - 13f), 16f, textColor, 1f);
    }

    private void paintRight(UiRenderContext context, UiTheme.Colors colors) {
      float labelX = rightCard.x() + 14f;
      float labelWidth = Math.min(88f, Math.max(54f, rightCard.width() * 0.36f));
      float valueX = labelX + labelWidth + 6f;
      float valueWidth = Math.max(1f, rightCard.right() - 14f - valueX);
      maxBuyLabel.draw(
          context, labelX, rightCard.y() + 10f, labelWidth, 24f, colors.mutedText(), 1f);
      maxBuyValue.draw(context, valueX, rightCard.y() + 10f, valueWidth, 24f, colors.text(), 1f);
      bufferLabel.draw(
          context, labelX, rightCard.y() + 40f, labelWidth, 24f, colors.mutedText(), 1f);
      bufferValue.draw(
          context,
          valueX,
          rightCard.y() + 40f,
          valueWidth,
          24f,
          AccountDashboardUiSupportV1.toneText(
              colors, risk.bufferTone(), AccountDashboardUiSupportV1.panelSurface(colors)),
          1f);
    }
  }

  private static final class PositionsPanelView extends UiContainer {
    private static final float[] FRACTIONS = {
      0.25f, 0.08f, 0.10f, 0.11f, 0.11f, 0.13f, 0.12f, 0.10f
    };
    private static final int FIRST_COLUMN_INSET = 8;
    private static final int FIRST_COLUMN_TRAILING_GAP = 8;
    private static final int CELL_TRAILING_GAP = 6;
    private final AccountDashboardContentV1.PositionsV1 content;
    private final AccountDashboardUiSupportV1.PreparedText title;
    private final AccountDashboardUiSupportV1.PreparedText countChip;
    private final Tabs filters;
    private final PositionRowsNode rowsNode;
    private final ScrollView scrollView;
    private final Button footerLink;
    private final AccountDashboardUiSupportV1.PreparedText footerStatus;
    private final AccountDashboardUiSupportV1.PreparedText[] headers =
        new AccountDashboardUiSupportV1.PreparedText[8];
    private final List<UiNode> focusTargets;

    PositionsPanelView(AccountDashboardContentV1.PositionsV1 content) {
      super(UiStyle.of().fillWidth(true).fillHeight(true));
      this.content = Objects.requireNonNull(content, "positions content");
      UiTheme.Colors colors = UiTheme.defaults().colors();
      title = AccountDashboardUiSupportV1.left(content.title(), "insignia15LTaa", 20);
      countChip = AccountDashboardUiSupportV1.center(content.countChip(), "default", 12);
      for (int column = 0; column < 8; column++) {
        headers[column] =
            column == 0 || column == 1
                ? AccountDashboardUiSupportV1.left(
                    content.columnHeaders().get(column), "default", 13)
                : AccountDashboardUiSupportV1.right(
                    content.columnHeaders().get(column), "default", 13);
      }
      filters =
          new Tabs(
              UiStyle.of().height(27).padding(2),
              content.filterLabels(),
              UiTextStyle.singleLine("insignia15LTaa", 12)
                  .alignment(UiTextAlignment.CENTER)
                  .ellipsize(true),
              colors.text(),
              colors.mutedText(),
              content.selectedFilter(),
              content.filterListener());
      UiProductionDataChainV1.bindControl(filters, "@account-positions-filter");
      rowsNode = new PositionRowsNode(content.rows(), content.selectedRowId());
      scrollView =
          new ScrollView(UiStyle.of().fillWidth(true).fillHeight(true).padding(2), rowsNode);
      footerStatus = AccountDashboardUiSupportV1.left(content.footerStatus(), "default", 12);
      footerLink =
          new Button(
              UiStyle.fixed(104, 24).padding(2),
              content.footerActionLabel(),
              UiTextStyle.singleLine("insignia15LTaa", 12)
                  .alignment(UiTextAlignment.CENTER)
                  .ellipsize(true),
              colors.focus(),
              colors.focus(),
              ignored -> {
                content.footerAction().run();
                return true;
              },
              false);
      footerLink.setEnabled(!content.footerActionLabel().isEmpty());
      if (!content.footerActionLabel().isEmpty()) {
        UiProductionDataChainV1.bindControl(footerLink, "@account-positions-all");
      }
      addChild(filters);
      addChild(scrollView);
      addChild(footerLink);
      List<UiNode> targets = new ArrayList<UiNode>();
      targets.add(filters);
      targets.add(scrollView);
      if (!content.footerActionLabel().isEmpty()) {
        targets.add(footerLink);
      }
      focusTargets = Collections.unmodifiableList(targets);
    }

    List<UiNode> focusTargets() {
      return focusTargets;
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 800, 420);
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
      title.layout(Math.max(32, width / 5), context);
      countChip.layout(48, context);
      int filterWidth = Math.min(168, Math.max(126, width / 5));
      UiLayoutPass.layoutChild(
          filters, UiRect.of(x + width - 12 - filterWidth, y + 8, filterWidth, 27), context);
      // ScrollView 放在 x+7 并带 2px 内边距，左右合计 18px；表头直接按同一行宽和
      // 8px 首列内边距布局，避免表头与行文字错列或压在选中边框上。
      int rowWidth = Math.max(1, width - 18);
      for (int column = 0; column < 8; column++) {
        headers[column].layout(
            Math.max(
                1,
                Math.round(rowWidth * FRACTIONS[column])
                    - (column == 0 ? FIRST_COLUMN_INSET : 0)
                    - CELL_TRAILING_GAP),
            context);
      }
      int footerHeight = 30;
      UiLayoutPass.layoutChild(
          scrollView,
          UiRect.of(
              x + 7, y + 72, Math.max(1, width - 14), Math.max(1, height - 72 - footerHeight)),
          context);
      footerStatus.layout(100, context);
      UiLayoutPass.layoutChild(
          footerLink, UiRect.of(x + width - 16 - 104, y + height - 28, 104, 24), context);
    }

    @Override
    public void paint(UiRenderContext context) {
      Objects.requireNonNull(context, "context");
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      AccountDashboardUiSupportV1.paintPanel(context, bounds(), CARD_RADIUS, false);
      title.draw(
          context,
          bounds().x() + 16f,
          bounds().y() + 8f,
          Math.max(34f, title.measuredWidth()),
          26f,
          colors.text(),
          1f);
      if (!content.countChip().isEmpty()) {
        float chipX = bounds().x() + 16f + Math.max(34f, title.measuredWidth()) + 8f;
        UiRect chip = UiRect.of(chipX, bounds().y() + 10f, 44f, 23f);
        UiRoundedGlassPaintV1.fillArmor(context, chip, colors.rail(), 0.96f, 8f);
        countChip.draw(
            context,
            chip.x() + 3f,
            chip.y(),
            chip.width() - 6f,
            chip.height(),
            colors.mutedText(),
            1f);
      }
      float innerX = bounds().x() + 14f;
      float rowX = scrollView.bounds().isPositive() ? scrollView.bounds().x() + 2f : innerX;
      float rowWidth =
          scrollView.bounds().isPositive()
              ? Math.max(1f, scrollView.bounds().width() - 4f)
              : Math.max(1f, bounds().width() - 18f);
      float cursor = rowX;
      for (int column = 0; column < 8; column++) {
        float columnWidth = rowWidth * FRACTIONS[column];
        float leadingInset = column == 0 ? FIRST_COLUMN_INSET : 0f;
        headers[column].draw(
            context,
            cursor + leadingInset,
            bounds().y() + 45f,
            Math.max(1f, columnWidth - leadingInset - CELL_TRAILING_GAP),
            23f,
            colors.mutedText(),
            1f);
        cursor += columnWidth;
      }
      UiRect footer =
          UiRect.of(
              bounds().x() + 8f,
              bounds().bottom() - 29f,
              Math.max(1f, bounds().width() - 16f),
              23f);
      UiRoundedGlassPaintV1.fillArmor(context, footer, colors.rail(), 0.86f, 8f);
      footerStatus.draw(
          context, bounds().x() + 18f, footer.y(), 100f, footer.height(), colors.mutedText(), 1f);
      super.paint(context);
    }
  }

  private static final class PositionRowsNode extends UiNode {
    private static final int ROW_HEIGHT = 52;
    private final List<AccountDashboardContentV1.PositionRowV1> rows;
    private final AccountDashboardUiSupportV1.PreparedText[][] cells;
    private int selectedIndex = -1;
    private int hoveredIndex = -1;

    PositionRowsNode(List<AccountDashboardContentV1.PositionRowV1> rows, String selectedRowId) {
      super(UiStyle.of().fillWidth(true));
      this.rows = rows;
      cells = new AccountDashboardUiSupportV1.PreparedText[rows.size()][8];
      for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
        AccountDashboardContentV1.PositionRowV1 row = rows.get(rowIndex);
        if (row.rowId().equals(selectedRowId)) {
          selectedIndex = rowIndex;
        }
        cells[rowIndex][0] =
            AccountDashboardUiSupportV1.left(row.companyName(), "insignia15LTaa", 15);
        cells[rowIndex][1] =
            AccountDashboardUiSupportV1.center(row.directionLabel(), "insignia15LTaa", 13);
        cells[rowIndex][2] = AccountDashboardUiSupportV1.right(row.quantity(), "default", 14);
        cells[rowIndex][3] = AccountDashboardUiSupportV1.right(row.averageCost(), "default", 14);
        cells[rowIndex][4] = AccountDashboardUiSupportV1.right(row.lastPrice(), "default", 14);
        cells[rowIndex][5] =
            AccountDashboardUiSupportV1.right(row.marketValue(), "insignia15LTaa", 14);
        cells[rowIndex][6] = AccountDashboardUiSupportV1.right(row.pnl(), "insignia15LTaa", 14);
        cells[rowIndex][7] = AccountDashboardUiSupportV1.right(row.shareLabel(), "default", 13);
      }
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(
          style(), widthSpec, heightSpec, 400, Math.max(1, rows.size() * ROW_HEIGHT));
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int width = Math.max(1, Math.round(assignedBounds.width()));
      for (int rowIndex = 0; rowIndex < cells.length; rowIndex++) {
        for (int column = 0; column < 8; column++) {
          int columnWidth =
              Math.max(
                  1,
                  Math.round(width * PositionsPanelView.FRACTIONS[column])
                      - (column == 0
                          ? PositionsPanelView.FIRST_COLUMN_INSET
                              + PositionsPanelView.FIRST_COLUMN_TRAILING_GAP
                          : column == 1 ? 12 : PositionsPanelView.CELL_TRAILING_GAP));
          cells[rowIndex][column].layout(columnWidth, context);
        }
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive() || rows.isEmpty()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
        AccountDashboardContentV1.PositionRowV1 row = rows.get(rowIndex);
        float rowY = bounds().y() + rowIndex * ROW_HEIGHT;
        UiRect rowBounds = UiRect.of(bounds().x(), rowY, bounds().width(), ROW_HEIGHT - 1f);
        if (rowIndex == selectedIndex) {
          UiRoundedGlassPaintV1.fillArmor(context, rowBounds.inset(1f), colors.surface(), 1f, 10f);
          UiRoundedGlassPaintV1.outlineArmor(
              context, rowBounds.inset(1f), colors.focus(), 0.38f, 1.1f, 10f);
        } else if (rowIndex == hoveredIndex) {
          UiRoundedGlassPaintV1.fillArmor(
              context, rowBounds.inset(1f), colors.surface(), 0.70f, 10f);
        } else {
          AccountDashboardUiSupportV1.hairline(
              context, bounds().x() + 2f, rowY, bounds().right() - 2f, false);
        }
        int rowSurface =
            rowIndex == selectedIndex
                ? TradingWorkstationPaletteV1.mixRgb(colors.surface(), colors.focus(), 0.04f)
                : rowIndex == hoveredIndex
                    ? TradingWorkstationPaletteV1.mixRgb(
                        AccountDashboardUiSupportV1.panelSurface(colors), colors.surface(), 0.56f)
                    : AccountDashboardUiSupportV1.panelSurface(colors);
        float cursor = bounds().x();
        for (int column = 0; column < 8; column++) {
          float columnWidth = bounds().width() * PositionsPanelView.FRACTIONS[column];
          if (column == 1) {
            float chipWidth = Math.min(44f, Math.max(32f, columnWidth - 4f));
            UiRect chip = UiRect.of(cursor, rowY + (ROW_HEIGHT - 24f) * 0.5f, chipWidth, 24f);
            AccountDashboardUiSupportV1.paintSoftChip(context, chip, row.directionTone(), 8f);
            cells[rowIndex][column].draw(
                context,
                chip.x() + 3f,
                chip.y(),
                Math.max(1f, chip.width() - 6f),
                chip.height(),
                AccountDashboardUiSupportV1.softChipText(colors, row.directionTone()),
                1f);
          } else if (column == 7) {
            cells[rowIndex][column].draw(
                context,
                cursor,
                rowY + 4f,
                Math.max(1f, columnWidth - 6f),
                22f,
                colors.mutedText(),
                1f);
            UiRect track =
                UiRect.of(cursor, rowY + ROW_HEIGHT - 12f, Math.max(1f, columnWidth - 10f), 8f);
            AccountDashboardUiSupportV1.paintProgressTrack(
                context, track, Math.min(1f, row.shareFraction() / 0.45f), row.companyColorArgb());
          } else {
            float cellX = cursor + (column == 0 ? PositionsPanelView.FIRST_COLUMN_INSET : 0f);
            float cellWidth =
                Math.max(
                    1f,
                    columnWidth
                        - (column == 0
                            ? PositionsPanelView.FIRST_COLUMN_INSET
                                + PositionsPanelView.FIRST_COLUMN_TRAILING_GAP
                            : PositionsPanelView.CELL_TRAILING_GAP));
            int color =
                column == 0
                    ? colors.ensureContrast(
                        row.companyColorArgb() != 0 ? row.companyColorArgb() : colors.text(),
                        rowSurface,
                        7.0d)
                    : column == 6
                        ? AccountDashboardUiSupportV1.toneText(colors, row.pnlTone(), rowSurface)
                        : colors.readableText(colors.text(), rowSurface);
            cells[rowIndex][column].draw(
                context, cellX, rowY, cellWidth, rowBounds.height(), color, 1f);
          }
          cursor += columnWidth;
        }
      }
    }

    @Override
    public boolean handleInput(UiInputEventV1 event) {
      Objects.requireNonNull(event, "event");
      if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
        int next = rowAt(event.x(), event.y());
        if (hoveredIndex != next) {
          hoveredIndex = next;
          invalidate(bounds());
        }
        return false;
      }
      if (event.kind() != UiInputEventV1.Kind.POINTER_DOWN) {
        return false;
      }
      int index = rowAt(event.x(), event.y());
      if (index < 0) {
        return false;
      }
      selectedIndex = index;
      rows.get(index).selectionAction().run();
      invalidate(bounds());
      return true;
    }

    @Override
    protected void onPointerExit() {
      if (hoveredIndex == -1) {
        return;
      }
      hoveredIndex = -1;
      invalidate(bounds());
    }

    private int rowAt(float x, float y) {
      if (bounds() == null || !bounds().contains(x, y) || rows.isEmpty()) {
        return -1;
      }
      int index = (int) ((y - bounds().y()) / ROW_HEIGHT);
      return index >= 0 && index < rows.size() ? index : -1;
    }
  }

  private static final class AllocationPanelView extends UiNode {
    private final int preferredWidth;
    private final AccountDashboardContentV1.AllocationV1 content;
    private final AccountDashboardUiSupportV1.PreparedText title;
    private final AccountDashboardUiSupportV1.PreparedText total;
    private final AccountDashboardUiSupportV1.PreparedText centerValue;
    private final AccountDashboardUiSupportV1.PreparedText centerLabel;
    private final List<AccountDashboardUiSupportV1.PreparedText> labels =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
    private final List<AccountDashboardUiSupportV1.PreparedText> values =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
    private float radius = 42f;
    private float centerX;
    private float centerY;
    private float legendX;
    private float legendWidth;
    private float legendY;

    AllocationPanelView(int preferredWidth, AccountDashboardContentV1.AllocationV1 content) {
      super(UiStyle.of().fillWidth(true).fillHeight(true));
      this.preferredWidth = preferredWidth;
      this.content = Objects.requireNonNull(content, "allocation content");
      title = AccountDashboardUiSupportV1.left(content.title(), "insignia15LTaa", 20);
      total = AccountDashboardUiSupportV1.right(content.totalValue(), "default", 14);
      centerValue = AccountDashboardUiSupportV1.center(content.centerValue(), "insignia15LTaa", 18);
      centerLabel = AccountDashboardUiSupportV1.center(content.centerLabel(), "default", 13);
      for (AccountDashboardContentV1.AllocationSliceV1 slice : content.slices()) {
        labels.add(AccountDashboardUiSupportV1.left(slice.label(), "default", 14));
        values.add(AccountDashboardUiSupportV1.right(slice.value(), "insignia15LTaa", 14));
      }
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, preferredWidth, 180);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      radius = AccountDashboardUiSupportV1.clamp((assignedBounds.height() - 66f) * 0.42f, 36f, 52f);
      float leftVisual = radius * 2f + 28f;
      centerX = assignedBounds.x() + Math.max(44f, Math.min(74f, leftVisual * 0.5f));
      centerY = assignedBounds.y() + assignedBounds.height() * 0.59f;
      legendX = assignedBounds.x() + Math.max(leftVisual, 122f);
      legendX = Math.min(legendX, assignedBounds.right() - 110f);
      legendWidth = Math.max(80f, assignedBounds.right() - 16f - legendX);
      legendY = assignedBounds.y() + 70f;
      title.layout(Math.max(1, Math.round(legendX - assignedBounds.x() - 24f)), context);
      total.layout(92, context);
      float centerWidth = Math.max(56f, radius * 1.35f);
      centerValue.layout(Math.round(centerWidth), context);
      centerLabel.layout(Math.round(centerWidth), context);
      for (int index = 0; index < labels.size(); index++) {
        labels.get(index).layout(Math.max(1, Math.round(legendLabelWidth())), context);
        values.get(index).layout(Math.max(1, Math.round(legendValueWidth())), context);
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      AccountDashboardUiSupportV1.paintPanel(context, bounds(), CARD_RADIUS, false);
      title.draw(
          context,
          bounds().x() + 16f,
          bounds().y() + 8f,
          Math.max(1f, legendX - bounds().x() - 24f),
          24f,
          colors.text(),
          1f);
      total.draw(
          context, bounds().right() - 108f, bounds().y() + 8f, 92f, 24f, colors.mutedText(), 1f);
      float innerRadius = radius * 0.59f;
      context.fillRingArc(centerX, centerY, innerRadius, radius, 0f, 360f, colors.rail(), 1f);
      float cursor = 0f;
      for (AccountDashboardContentV1.AllocationSliceV1 slice : content.slices()) {
        float sweep = slice.fraction() * 360f;
        if (sweep > 0.01f) {
          context.fillRingArc(
              centerX, centerY, innerRadius, radius, cursor, sweep, slice.colorArgb(), 1f);
          cursor += sweep;
        }
      }
      float centerWidth = Math.max(56f, radius * 1.35f);
      int centerValueHeight = Math.max(1, centerValue.lineHeight());
      int centerLabelHeight = Math.max(1, centerLabel.lineHeight());
      int centerStackGap = 2;
      float centerStackTop =
          centerY - (centerValueHeight + centerLabelHeight + centerStackGap) * 0.5f;
      centerValue.draw(
          context,
          centerX - centerWidth * 0.5f,
          centerStackTop,
          centerWidth,
          centerValueHeight,
          colors.text(),
          1f);
      centerLabel.draw(
          context,
          centerX - centerWidth * 0.5f,
          centerStackTop + centerValueHeight + centerStackGap,
          centerWidth,
          centerLabelHeight,
          colors.mutedText(),
          1f);
      for (int index = 0; index < content.slices().size(); index++) {
        AccountDashboardContentV1.AllocationSliceV1 slice = content.slices().get(index);
        float rowY = legendY + index * 35f;
        UiRoundedGlassPaintV1.fill(
            context, UiRect.of(legendX, rowY - 7f, 8f, 8f), slice.colorArgb(), 1f, 4f);
        labels
            .get(index)
            .draw(
                context,
                legendX + 16f,
                rowY - 9f,
                Math.max(1f, legendLabelWidth()),
                24f,
                colors.mutedText(),
                1f);
        values
            .get(index)
            .draw(
                context,
                legendX + legendWidth - legendValueWidth(),
                rowY - 9f,
                legendValueWidth(),
                24f,
                colors.text(),
                1f);
      }
    }

    private float legendValueWidth() {
      return Math.min(82f, Math.max(48f, legendWidth * 0.36f));
    }

    private float legendLabelWidth() {
      return Math.max(1f, legendWidth - 16f - legendValueWidth() - 6f);
    }
  }

  private static final class MarginPanelView extends UiNode {
    private final int preferredWidth;
    private final AccountDashboardContentV1.MarginV1 content;
    private final AccountDashboardUiSupportV1.PreparedText title;
    private final AccountDashboardUiSupportV1.PreparedText available;
    private final List<AccountDashboardUiSupportV1.PreparedText> labels =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
    private final List<AccountDashboardUiSupportV1.PreparedText> values =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText>();

    MarginPanelView(int preferredWidth, AccountDashboardContentV1.MarginV1 content) {
      super(UiStyle.of().fillWidth(true).fillHeight(true));
      this.preferredWidth = preferredWidth;
      this.content = Objects.requireNonNull(content, "margin content");
      title = AccountDashboardUiSupportV1.left(content.title(), "insignia15LTaa", 20);
      available =
          AccountDashboardUiSupportV1.right(
              content.availableLabel() + " " + content.availableValue(), "insignia15LTaa", 14);
      for (AccountDashboardContentV1.MarginRowV1 row : content.rows()) {
        labels.add(AccountDashboardUiSupportV1.left(row.label(), "default", 14));
        values.add(AccountDashboardUiSupportV1.right(row.value(), "insignia15LTaa", 14));
      }
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, preferredWidth, 160);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int width = Math.max(1, Math.round(assignedBounds.width() - 32f));
      title.layout(Math.max(30, width / 3), context);
      available.layout(Math.min(170, Math.max(90, width / 2)), context);
      for (int index = 0; index < labels.size(); index++) {
        labels.get(index).layout(Math.max(24, width - 94), context);
        values.get(index).layout(90, context);
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      AccountDashboardUiSupportV1.paintPanel(context, bounds(), CARD_RADIUS, false);
      title.draw(
          context,
          bounds().x() + 16f,
          bounds().y() + 8f,
          Math.max(30f, (bounds().width() - 32f) / 3f),
          24f,
          colors.text(),
          1f);
      float availableWidth = Math.min(170f, Math.max(90f, (bounds().width() - 32f) / 2f));
      available.draw(
          context,
          bounds().right() - 16f - availableWidth,
          bounds().y() + 8f,
          availableWidth,
          24f,
          colors.focus(),
          1f);
      float innerX = bounds().x() + 16f;
      float innerWidth = Math.max(1f, bounds().width() - 32f);
      float top = bounds().y() + 41f;
      for (int index = 0; index < content.rows().size(); index++) {
        AccountDashboardContentV1.MarginRowV1 row = content.rows().get(index);
        float rowY = top + index * 32f + (index >= 3 ? 3f : 0f);
        labels
            .get(index)
            .draw(
                context,
                innerX,
                rowY,
                Math.max(24f, innerWidth - 94f),
                17f,
                colors.mutedText(),
                1f);
        values
            .get(index)
            .draw(
                context,
                innerX + innerWidth - 90f,
                rowY,
                90f,
                17f,
                AccountDashboardUiSupportV1.toneText(
                    colors, row.tone(), AccountDashboardUiSupportV1.panelSurface(colors)),
                1f);
        AccountDashboardUiSupportV1.paintSemanticProgressTrack(
            context, UiRect.of(innerX, rowY + 18f, innerWidth, 9f), row.fraction(), row.tone());
      }
    }
  }
}
