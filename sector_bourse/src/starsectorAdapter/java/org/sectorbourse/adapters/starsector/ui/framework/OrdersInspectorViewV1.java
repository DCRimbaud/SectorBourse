/*
 * 职责：把 OrdersInspectorContentV1 排成 v0.10.0 订单检查器，保留详情、价格路径、约束、切片与双动作。
 * 数据流：固定视口与不可变已格式化内容输出 retained 卡片、折线、表格行和真实 Button 节点。
 * 不变量：所有分区严格位于视口内；历史模式不显示活动撤单语义；每个可见动作接入显式回调。
 * 边界：不读取订单快照或会话状态，不计算金额/订单状态，不拥有弹窗或滚动容器。
 * 失败语义：非正尺寸在构造期拒绝；无选中委托时只显示明确空提示并禁用两项动作。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 订单工作区右侧的生产 retained 检查器。 */
public final class OrdersInspectorViewV1 extends UiContainer implements RetainedPageViewV1 {
  private static final float PAD = 10f;
  private static final float GAP = 10f;
  private static final float ACTION_HEIGHT = 32f;
  private static final float CARD_RADIUS = 10f;
  private static final int FIELD_COUNT = 6;
  private static final float FIELD_GAP = 8f;
  private static final float FIELD_LABEL_VALUE_GAP = 4f;

  private final int width;
  private final int height;
  private final OrdersInspectorContentV1 content;
  private final Button primaryButton;
  private final Button secondaryButton;
  private final List<UiNode> focusTargets;

  private UiRect detailsRect = UiRect.EMPTY;
  private UiRect priceRect = UiRect.EMPTY;
  private UiRect constraintsRect = UiRect.EMPTY;
  private UiRect slicesRect = UiRect.EMPTY;
  private UiRect actionsRect = UiRect.EMPTY;
  private UiRect plotRect = UiRect.EMPTY;
  private UiRect progressRect = UiRect.EMPTY;
  private final List<UiRect> fieldRows = new ArrayList<UiRect>(FIELD_COUNT);
  private final float[] fieldCellWidths = new float[FIELD_COUNT];
  private final float[] fieldLabelWidths = new float[FIELD_COUNT];
  private final float[] fieldValueWidths = new float[FIELD_COUNT];
  private final List<UiRect> constraintRows = new ArrayList<UiRect>();
  private final List<UiRect> sliceRows = new ArrayList<UiRect>();

  private final AccountDashboardUiSupportV1.PreparedText emptyText;
  private final AccountDashboardUiSupportV1.PreparedText detailsTitle;
  private final AccountDashboardUiSupportV1.PreparedText statusLabel;
  private final AccountDashboardUiSupportV1.PreparedText companyName;
  private final AccountDashboardUiSupportV1.PreparedText sideLabel;
  private final AccountDashboardUiSupportV1.PreparedText typeLabel;
  private final AccountDashboardUiSupportV1.PreparedText progressLabel;
  private final AccountDashboardUiSupportV1.PreparedText remainingLabel;
  private final AccountDashboardUiSupportV1.PreparedText[] fieldLabels =
      new AccountDashboardUiSupportV1.PreparedText[FIELD_COUNT];
  private final AccountDashboardUiSupportV1.PreparedText[] fieldValues =
      new AccountDashboardUiSupportV1.PreparedText[FIELD_COUNT];

  private final AccountDashboardUiSupportV1.PreparedText priceTitle;
  private final AccountDashboardUiSupportV1.PreparedText priceBadge;
  private final AccountDashboardUiSupportV1.PreparedText currentValue;
  private final AccountDashboardUiSupportV1.PreparedText currentLabel;
  private final AccountDashboardUiSupportV1.PreparedText distanceText;

  private final AccountDashboardUiSupportV1.PreparedText constraintsTitle;
  private final List<AccountDashboardUiSupportV1.PreparedText> constraintLabels =
      new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
  private final List<AccountDashboardUiSupportV1.PreparedText> constraintValues =
      new ArrayList<AccountDashboardUiSupportV1.PreparedText>();

  private final AccountDashboardUiSupportV1.PreparedText slicesTitle;
  private final List<AccountDashboardUiSupportV1.PreparedText> sliceDates =
      new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
  private final List<AccountDashboardUiSupportV1.PreparedText> sliceQuantities =
      new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
  private final List<AccountDashboardUiSupportV1.PreparedText> slicePrices =
      new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
  private final List<AccountDashboardUiSupportV1.PreparedText> sliceStatuses =
      new ArrayList<AccountDashboardUiSupportV1.PreparedText>();

  public OrdersInspectorViewV1(int width, int height, OrdersInspectorContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("orders inspector requires positive size");
    }
    this.width = width;
    this.height = height;
    this.content = Objects.requireNonNull(content, "content");
    UiProductionDataChainV1.bindField(this, "orders.selected");
    UiProductionDataChainV1.bindField(this, "orders.inspector");
    UiProductionDataChainV1.bindField(this, "orders.slices");

    emptyText = content.hasSelection() ? null : textLeft(content.emptyMessage(), "default12", 17);
    OrdersInspectorContentV1.DetailsV1 details = content.details();
    if (details != null) {
      detailsTitle = textLeft(details.title(), "default13bold", 18);
      statusLabel = textCenter(details.statusLabel(), "default10bold", 14);
      companyName = AccountDashboardUiSupportV1.left(details.companyName(), "default16bold", 20);
      sideLabel = textCenter(details.sideLabel(), "default10bold", 14);
      typeLabel = textCenter(details.typeLabel(), "default10", 14);
      progressLabel = textLeft(details.progressLabel(), "default10", 14);
      remainingLabel = textRight(details.remainingLabel(), "default10bold", 14);
      for (int index = 0; index < FIELD_COUNT; index++) {
        OrdersInspectorContentV1.KeyValueV1 field = details.fields().get(index);
        fieldLabels[index] = textLeft(field.label(), "default10", 14);
        fieldValues[index] = textRight(field.value(), "default11bold", 15);
      }
    } else {
      detailsTitle = null;
      statusLabel = null;
      companyName = null;
      sideLabel = null;
      typeLabel = null;
      progressLabel = null;
      remainingLabel = null;
    }

    OrdersInspectorContentV1.PricePathV1 path = content.pricePath();
    if (path != null) {
      priceTitle = textLeft(path.title(), "default13bold", 18);
      priceBadge = textCenter(path.badgeLabel(), "default10bold", 14);
      currentValue = textLeft(path.currentValue(), "default12bold", 16);
      currentLabel = textLeft(path.currentLabel(), "default10", 14);
      distanceText = textRight(path.distanceText(), "default10", 14);
    } else {
      priceTitle = null;
      priceBadge = null;
      currentValue = null;
      currentLabel = null;
      distanceText = null;
    }

    OrdersInspectorContentV1.ConstraintsV1 constraints = content.constraints();
    if (constraints != null) {
      constraintsTitle = textLeft(constraints.title(), "default13bold", 18);
      for (OrdersInspectorContentV1.KeyValueV1 row : constraints.rows()) {
        constraintLabels.add(textLeft(row.label(), "default10", 14));
        constraintValues.add(textRight(row.value(), "default11bold", 15));
      }
    } else {
      constraintsTitle = null;
    }

    OrdersInspectorContentV1.SlicesV1 slices = content.slices();
    if (slices != null) {
      slicesTitle = textLeft(slices.title(), "default13bold", 18);
      for (OrdersInspectorContentV1.SliceRowV1 row : slices.rows()) {
        sliceDates.add(textLeft(row.date(), "default10", 14));
        sliceQuantities.add(textLeft(row.quantity(), "default10bold", 14));
        slicePrices.add(textRight(row.price(), "default10bold", 14));
        sliceStatuses.add(textRight(row.status(), "default10", 14));
      }
    } else {
      slicesTitle = null;
    }

    OrdersInspectorContentV1.ActionsV1 actions = content.actions();
    primaryButton = actionButton(actions == null ? disabledPrimary(content) : actions.primary());
    secondaryButton =
        actionButton(actions == null ? disabledSecondary(content) : actions.secondary());
    addChild(primaryButton);
    addChild(secondaryButton);
    focusTargets =
        Collections.unmodifiableList(Arrays.<UiNode>asList(primaryButton, secondaryButton));
  }

  @Override
  public List<UiNode> focusTargets() {
    return focusTargets;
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
    float viewWidth = assignedBounds.width();
    float viewHeight = assignedBounds.height();
    float innerX = assignedBounds.x() + PAD;
    float innerY = assignedBounds.y() + PAD;
    float innerW = Math.max(1f, viewWidth - PAD * 2f);
    float innerH = Math.max(1f, viewHeight - PAD * 2f);

    actionsRect = UiRect.of(innerX, innerY + innerH - ACTION_HEIGHT, innerW, ACTION_HEIGHT);
    if (!content.hasSelection()) {
      detailsRect = UiRect.of(innerX, innerY, innerW, Math.max(120f, innerH - ACTION_HEIGHT - GAP));
      priceRect = UiRect.EMPTY;
      constraintsRect = UiRect.EMPTY;
      slicesRect = UiRect.EMPTY;
      emptyText.layout(Math.max(1, Math.round(innerW - 28f)), context);
      layoutActions(context);
      return;
    }

    float detailsH = clamp(innerH * 0.25f, 194f, 212f);
    float priceH =
        content.history() ? clamp(innerH * 0.28f, 220f, 250f) : clamp(innerH * 0.26f, 210f, 234f);
    float constraintsH = content.history() ? 204f : 190f;
    float availableSlices =
        innerH - detailsH - priceH - constraintsH - GAP * 3f - GAP - ACTION_HEIGHT;
    float slicesH = Math.max(118f, availableSlices);

    detailsRect = UiRect.of(innerX, innerY, innerW, detailsH);
    priceRect = UiRect.of(innerX, detailsRect.bottom() + GAP, innerW, priceH);
    constraintsRect = UiRect.of(innerX, priceRect.bottom() + GAP, innerW, constraintsH);
    slicesRect = UiRect.of(innerX, constraintsRect.bottom() + GAP, innerW, slicesH);

    progressRect =
        UiRect.of(
            detailsRect.x() + 14f,
            detailsRect.y() + 90f,
            Math.max(1f, detailsRect.width() - 28f),
            10f);
    plotRect =
        UiRect.of(
            priceRect.x() + 14f,
            priceRect.y() + 42f,
            Math.max(1f, priceRect.width() - 28f),
            Math.max(40f, priceRect.height() - 86f));

    int detailTextWidth = Math.max(1, Math.round(detailsRect.width() - 28f));
    // 标题只占用状态胶囊之前的可用横带，既不再被固定 96px 截断，也不会压住右侧状态。
    detailsTitle.layout(Math.max(1, Math.round(detailsRect.width() - 14f - 84f - 8f)), context);
    statusLabel.layout(76, context);
    companyName.layout(Math.max(1, detailTextWidth - 128), context);
    sideLabel.layout(46, context);
    typeLabel.layout(50, context);
    progressLabel.layout(Math.max(1, Math.round(detailTextWidth * 0.62f)), context);
    remainingLabel.layout(Math.max(1, Math.round(detailTextWidth * 0.32f)), context);
    layoutFieldColumnWidths(detailTextWidth, context);
    for (int index = 0; index < FIELD_COUNT; index++) {
      fieldLabels[index].layout(Math.max(1, Math.round(fieldLabelWidths[index])), context);
      fieldValues[index].layout(Math.max(1, Math.round(fieldValueWidths[index])), context);
    }

    priceTitle.layout(100, context);
    priceBadge.layout(104, context);
    currentValue.layout(76, context);
    currentLabel.layout(54, context);
    distanceText.layout(126, context);

    constraintsTitle.layout(Math.max(1, Math.round(constraintsRect.width() - 28f)), context);
    int constraintWidth = Math.max(1, Math.round(constraintsRect.width() - 28f));
    for (int index = 0; index < constraintLabels.size(); index++) {
      constraintLabels.get(index).layout(Math.max(1, Math.round(constraintWidth * 0.56f)), context);
      constraintValues.get(index).layout(Math.max(1, Math.round(constraintWidth * 0.40f)), context);
    }

    slicesTitle.layout(96, context);
    if (!sliceDates.isEmpty()) {
      for (int index = 0; index < sliceDates.size(); index++) {
        sliceDates.get(index).layout(72, context);
        sliceQuantities.get(index).layout(70, context);
        slicePrices.get(index).layout(70, context);
        sliceStatuses.get(index).layout(64, context);
      }
    }

    rebuildRowRects(context);
    layoutActions(context);
  }

  /**
   * 按每一对字段的自然文本宽度分配两列空间。
   *
   * <p>等宽半栏方案会让较长的英文标签与批次值略超可用宽度而被省略。这里先按两行真实文本需求按比例分配，再把 每个单元格内部拆成标签与右对齐值，既保留两列三行结构，也允许不同语言自然伸缩。
   */
  private void layoutFieldColumnWidths(float detailTextWidth, UiTextMeasureContext context) {
    float availableForRows = Math.max(2f, detailTextWidth - FIELD_GAP);
    for (int row = 0; row < FIELD_COUNT / 2; row++) {
      int left = row * 2;
      int right = left + 1;
      float leftDemand =
          fieldLabels[left].naturalWidth(context)
              + FIELD_LABEL_VALUE_GAP
              + fieldValues[left].naturalWidth(context);
      float rightDemand =
          fieldLabels[right].naturalWidth(context)
              + FIELD_LABEL_VALUE_GAP
              + fieldValues[right].naturalWidth(context);
      float totalDemand = Math.max(1f, leftDemand + rightDemand);
      // 空间充足时先满足各自自然宽度，再把余量按需求比例摊回，避免短字段被无谓拉宽。
      float leftCell =
          leftDemand <= 0f
              ? availableForRows * 0.5f
              : availableForRows * (leftDemand / totalDemand);
      if (leftDemand + rightDemand <= availableForRows) {
        float extra = availableForRows - (leftDemand + rightDemand);
        leftCell = leftDemand + extra * (leftDemand / totalDemand);
      }
      fieldCellWidths[left] = Math.max(1f, leftCell);
      fieldCellWidths[right] = Math.max(1f, availableForRows - fieldCellWidths[left]);
      splitFieldTextWidth(left, context);
      splitFieldTextWidth(right, context);
    }
  }

  /** 在单个字段格内按标签与值自然宽度切分；空间不足时按比例收缩而不互相覆盖。 */
  private void splitFieldTextWidth(int index, UiTextMeasureContext context) {
    float cellWidth = fieldCellWidths[index];
    float contentWidth = Math.max(1f, cellWidth - FIELD_LABEL_VALUE_GAP);
    float labelDemand = fieldLabels[index].naturalWidth(context);
    float valueDemand = fieldValues[index].naturalWidth(context);
    float totalDemand = labelDemand + valueDemand;
    if (totalDemand <= contentWidth || totalDemand <= 0f) {
      fieldLabelWidths[index] = Math.max(1f, Math.min(contentWidth, labelDemand));
      fieldValueWidths[index] = Math.max(1f, contentWidth - fieldLabelWidths[index]);
      return;
    }
    fieldLabelWidths[index] = Math.max(1f, contentWidth * (labelDemand / totalDemand));
    fieldValueWidths[index] = Math.max(1f, contentWidth - fieldLabelWidths[index]);
  }

  private void rebuildRowRects(UiTextMeasureContext context) {
    fieldRows.clear();
    if (detailsRect.isPositive()) {
      for (int row = 0; row < FIELD_COUNT / 2; row++) {
        int left = row * 2;
        int right = left + 1;
        float leftX = detailsRect.x() + 14f;
        float rightX = leftX + fieldCellWidths[left] + FIELD_GAP;
        fieldRows.add(
            UiRect.of(leftX, detailsRect.y() + 117f + row * 28f, fieldCellWidths[left], 24f));
        fieldRows.add(
            UiRect.of(rightX, detailsRect.y() + 117f + row * 28f, fieldCellWidths[right], 24f));
      }
    }
    constraintRows.clear();
    if (constraintsRect.isPositive() && constraintsTitle != null) {
      int count = constraintLabels.size();
      for (int index = 0; index < count; index++) {
        constraintRows.add(
            UiRect.of(
                constraintsRect.x() + 14f,
                constraintsRect.y() + 44f + index * 28f,
                Math.max(1f, constraintsRect.width() - 28f),
                24f));
      }
    }
    sliceRows.clear();
    if (slicesRect.isPositive() && slicesTitle != null) {
      float step = sliceRowStep(slicesRect.height(), Math.max(1, sliceDates.size()));
      for (int index = 0; index < sliceDates.size(); index++) {
        sliceRows.add(
            UiRect.of(
                slicesRect.x() + 12f,
                slicesRect.y() + 40f + index * step,
                Math.max(1f, slicesRect.width() - 24f),
                step));
      }
    }
  }

  private void layoutActions(UiTextMeasureContext context) {
    float gap = 8f;
    float half = Math.max(1f, (actionsRect.width() - gap) * 0.5f);
    UiLayoutPass.layoutChild(
        primaryButton, UiRect.of(actionsRect.x(), actionsRect.y(), half, ACTION_HEIGHT), context);
    UiLayoutPass.layoutChild(
        secondaryButton,
        UiRect.of(actionsRect.x() + half + gap, actionsRect.y(), half, ACTION_HEIGHT),
        context);
  }

  @Override
  public void paint(UiRenderContext context) {
    UiTheme.Colors colors = context.theme().colors();
    if (!content.hasSelection()) {
      AccountDashboardUiSupportV1.paintPanel(context, detailsRect, CARD_RADIUS, true);
      emptyText.draw(
          context,
          detailsRect.x() + 14f,
          detailsRect.y() + 14f,
          Math.max(1f, detailsRect.width() - 28f),
          52f,
          colors.mutedText(),
          1f);
      super.paint(context);
      return;
    }

    paintDetails(context, colors);
    paintPricePath(context, colors);
    paintConstraints(context, colors);
    paintSlices(context, colors);
    super.paint(context);
  }

  private void paintDetails(UiRenderContext context, UiTheme.Colors colors) {
    AccountDashboardUiSupportV1.paintPanel(context, detailsRect, CARD_RADIUS, true);
    OrdersInspectorContentV1.DetailsV1 details = content.details();
    detailsTitle.draw(
        context,
        detailsRect.x() + 14f,
        detailsRect.y() + 10f,
        Math.max(1f, detailsRect.width() - 14f - 84f - 8f),
        22f,
        colors.text(),
        1f);
    UiRect statusChip = UiRect.of(detailsRect.right() - 84f, detailsRect.y() + 9f, 70f, 23f);
    AccountDashboardUiSupportV1.paintSoftChip(
        context, statusChip, details.statusTone().semanticTone(), 9f);
    statusLabel.draw(
        context,
        statusChip.x() + 4f,
        statusChip.y() + 4f,
        statusChip.width() - 8f,
        statusChip.height() - 8f,
        AccountDashboardUiSupportV1.softChipText(colors, details.statusTone().semanticTone()),
        1f);
    float companyWidth = Math.max(1f, companyName.measuredWidth() + 1f);
    companyName.draw(
        context,
        detailsRect.x() + 14f,
        detailsRect.y() + 38f,
        companyWidth,
        25f,
        colors.ensureContrast(details.companyColorArgb(), colors.surface(), 7.0d),
        1f);
    float chipX = Math.min(detailsRect.right() - 104f, detailsRect.x() + 14f + companyWidth + 8f);
    UiRect sideChip = UiRect.of(chipX, detailsRect.y() + 39f, 44f, 22f);
    AccountDashboardUiSupportV1.paintSoftChip(
        context, sideChip, details.sideTone().semanticTone(), 8f);
    sideLabel.draw(
        context,
        sideChip.x() + 3f,
        sideChip.y() + 4f,
        sideChip.width() - 6f,
        sideChip.height() - 8f,
        details.sideTone().argb(colors),
        1f);
    UiRect typeChip = UiRect.of(sideChip.right() + 6f, sideChip.y(), 46f, 22f);
    AccountDashboardUiSupportV1.paintSoftChip(context, typeChip, UiSemanticToneV1.MUTED, 8f);
    typeLabel.draw(
        context,
        typeChip.x() + 3f,
        typeChip.y() + 4f,
        typeChip.width() - 6f,
        typeChip.height() - 8f,
        colors.mutedText(),
        1f);
    progressLabel.draw(
        context,
        progressRect.x(),
        progressRect.y() - 22f,
        progressRect.width() * 0.62f,
        15f,
        colors.mutedText(),
        1f);
    remainingLabel.draw(
        context,
        progressRect.right() - progressRect.width() * 0.34f,
        progressRect.y() - 22f,
        progressRect.width() * 0.34f,
        15f,
        colors.text(),
        1f);
    AccountDashboardUiSupportV1.paintSemanticProgressTrack(
        context, progressRect, details.progressFraction(), details.sideTone().semanticTone());
    AccountDashboardUiSupportV1.paintTicks(
        context,
        progressRect.x() + 3f,
        progressRect.y() - 2f,
        progressRect.right() - 3f,
        12,
        progressRect.height() + 4f,
        colors.border(),
        0.30f);
    float progressKnobX =
        progressRect.x() + progressRect.width() * clamp(details.progressFraction(), 0f, 1f);
    UiRoundedGlassPaintV1.fillCircle(
        context,
        progressKnobX,
        progressRect.y() + progressRect.height() * 0.5f,
        5.2f,
        colors.surface(),
        1f);
    UiRoundedGlassPaintV1.outlineCircle(
        context,
        progressKnobX,
        progressRect.y() + progressRect.height() * 0.5f,
        5.2f,
        AccountDashboardUiSupportV1.semanticProgressFill(colors, details.sideTone().semanticTone()),
        0.92f,
        1.25f);

    for (int index = 0; index < FIELD_COUNT && index < fieldRows.size(); index++) {
      UiRect row = fieldRows.get(index);
      OrdersInspectorContentV1.KeyValueV1 field = details.fields().get(index);
      fieldLabels[index].draw(
          context, row.x(), row.y() + 3f, fieldLabelWidths[index], 16f, colors.mutedText(), 1f);
      fieldValues[index].draw(
          context,
          row.right() - fieldValueWidths[index],
          row.y() + 2f,
          fieldValueWidths[index],
          17f,
          field.valueTone().argb(colors),
          1f);
      AccountDashboardUiSupportV1.hairline(context, row.x(), row.bottom() - 1f, row.right(), false);
    }
  }

  private void paintPricePath(UiRenderContext context, UiTheme.Colors colors) {
    OrdersInspectorContentV1.PricePathV1 path = content.pricePath();
    AccountDashboardUiSupportV1.paintPanel(context, priceRect, CARD_RADIUS, false);
    priceTitle.draw(context, priceRect.x() + 14f, priceRect.y() + 8f, 110f, 24f, colors.text(), 1f);
    UiRect badge = UiRect.of(priceRect.right() - 104f, priceRect.y() + 9f, 90f, 23f);
    AccountDashboardUiSupportV1.paintSoftChip(context, badge, UiSemanticToneV1.ACCENT, 8f);
    int badgeInset = UiBoxes.ARMOR_TEXT_INSET_COMPACT;
    priceBadge.draw(
        context,
        badge.x() + badgeInset,
        badge.y(),
        badge.width() - badgeInset * 2f,
        badge.height(),
        AccountDashboardUiSupportV1.softChipText(colors, UiSemanticToneV1.ACCENT),
        1f);
    // 价格路径绘制区采用独立浅凹底和双向细网格，让折线与限价虚线有明确图面，
    // 同时不增加任何业务标注，避免把装饰误读成新的价格数据。
    UiRoundedGlassPaintV1.fillArmor(context, plotRect, colors.rail(), 0.70f, 7f);
    UiRoundedGlassPaintV1.outlineArmor(context, plotRect, colors.border(), 0.34f, 1f, 7f);
    for (int index = 0; index < 4; index++) {
      float y = plotRect.y() + plotRect.height() * index / 3f;
      AccountDashboardUiSupportV1.hairline(context, plotRect.x(), y, plotRect.right(), false);
      float x = plotRect.x() + plotRect.width() * index / 3f;
      context.fill(UiRect.of(x, plotRect.y(), 1f, plotRect.height()), colors.border(), 0.14f);
    }
    List<Float> points = path.points();
    float minimum = Float.POSITIVE_INFINITY;
    float maximum = Float.NEGATIVE_INFINITY;
    for (Float point : points) {
      minimum = Math.min(minimum, point.floatValue());
      maximum = Math.max(maximum, point.floatValue());
    }
    if (path.markerVisible()) {
      minimum = Math.min(minimum, path.markerPrice());
      maximum = Math.max(maximum, path.markerPrice());
    }
    float span = Math.max(0.0001f, maximum - minimum);
    float previousX = plotRect.x();
    float previousY =
        plotRect.bottom() - ((points.get(0).floatValue() - minimum) / span) * plotRect.height();
    for (int index = 1; index < points.size(); index++) {
      float x = plotRect.x() + plotRect.width() * index / Math.max(1, points.size() - 1);
      float y =
          plotRect.bottom()
              - ((points.get(index).floatValue() - minimum) / span) * plotRect.height();
      context.drawLine(previousX, previousY, x, y, colors.focus(), 1.8f, 0.96f);
      previousX = x;
      previousY = y;
    }
    UiRoundedGlassPaintV1.fillCircle(context, previousX, previousY, 4.8f, colors.focus(), 0.18f);
    UiRoundedGlassPaintV1.fillCircle(context, previousX, previousY, 2.5f, colors.focus(), 0.96f);
    if (path.markerVisible()) {
      float markerY =
          plotRect.bottom() - ((path.markerPrice() - minimum) / span) * plotRect.height();
      for (float x = plotRect.x(); x < plotRect.right(); x += 9f) {
        context.drawLine(
            x, markerY, Math.min(plotRect.right(), x + 5f), markerY, colors.focus(), 1.2f, 0.58f);
      }
    }
    float bottomY = priceRect.bottom() - 20f;
    float currentValueWidth = Math.max(1f, currentValue.measuredWidth() + 1f);
    currentValue.draw(
        context, priceRect.x() + 14f, bottomY, currentValueWidth, 18f, colors.text(), 1f);
    currentLabel.draw(
        context,
        priceRect.x() + 14f + currentValueWidth + 8f,
        bottomY,
        56f,
        18f,
        colors.mutedText(),
        1f);
    distanceText.draw(
        context, priceRect.right() - 138f, bottomY, 124f, 18f, colors.mutedText(), 1f);
  }

  private void paintConstraints(UiRenderContext context, UiTheme.Colors colors) {
    OrdersInspectorContentV1.ConstraintsV1 constraints = content.constraints();
    AccountDashboardUiSupportV1.paintPanel(context, constraintsRect, CARD_RADIUS, true);
    constraintsTitle.draw(
        context,
        constraintsRect.x() + 14f,
        constraintsRect.y() + 8f,
        Math.max(1f, constraintsRect.width() - 28f),
        24f,
        colors.text(),
        1f);
    for (int index = 0; index < constraintRows.size(); index++) {
      UiRect row = constraintRows.get(index);
      OrdersInspectorContentV1.KeyValueV1 item = constraints.rows().get(index);
      if (index == constraints.highlightedRow()) {
        UiRect highlight =
            UiRect.of(row.x() - 6f, row.y() - 2f, row.width() + 12f, row.height() + 2f);
        int highlightSurface =
            TradingWorkstationPaletteV1.mixRgb(colors.surface(), colors.focus(), 0.12f);
        // 高亮行先按原来的 12% 焦点色预合成不透明面层，再交给共享装甲板；
        // 这样选中提示仍有清楚的实体边界，而不是在半透明底外再挂一条细蓝线。
        UiRoundedGlassPaintV1.fillPanel(
            context, highlight, highlightSurface, 1f, 8f, colors.focus(), 0.28f);
      }
      constraintLabels
          .get(index)
          .draw(context, row.x(), row.y() + 3f, row.width() * 0.56f, 16f, colors.mutedText(), 1f);
      constraintValues
          .get(index)
          .draw(
              context,
              row.right() - row.width() * 0.42f,
              row.y() + 2f,
              row.width() * 0.42f,
              17f,
              AccountDashboardUiSupportV1.toneText(
                  colors, item.valueTone().semanticTone(), colors.surface()),
              1f);
      if (index + 1 < constraintRows.size()) {
        AccountDashboardUiSupportV1.hairline(
            context, row.x(), row.bottom() - 1f, row.right(), false);
      }
    }
  }

  private void paintSlices(UiRenderContext context, UiTheme.Colors colors) {
    OrdersInspectorContentV1.SlicesV1 slices = content.slices();
    AccountDashboardUiSupportV1.paintPanel(context, slicesRect, CARD_RADIUS, false);
    slicesTitle.draw(
        context, slicesRect.x() + 14f, slicesRect.y() + 8f, 96f, 24f, colors.text(), 1f);
    for (int index = 0; index < sliceRows.size(); index++) {
      UiRect row = sliceRows.get(index);
      OrdersInspectorContentV1.SliceRowV1 slice = slices.rows().get(index);
      AccountDashboardUiSupportV1.hairline(context, row.x(), row.y(), row.right(), false);
      sliceDates
          .get(index)
          .draw(context, row.x() + 2f, row.y() + 6f, 68f, 17f, colors.mutedText(), 1f);
      sliceQuantities
          .get(index)
          .draw(context, row.x() + 78f, row.y() + 6f, 66f, 17f, colors.text(), 1f);
      slicePrices
          .get(index)
          .draw(context, row.right() - 130f, row.y() + 6f, 64f, 17f, colors.text(), 1f);
      sliceStatuses
          .get(index)
          .draw(
              context,
              row.right() - 60f,
              row.y() + 6f,
              60f,
              17f,
              AccountDashboardUiSupportV1.toneText(
                  colors,
                  slice.statusTone().semanticTone(),
                  AccountDashboardUiSupportV1.panelSurface(colors)),
              1f);
    }
  }

  private static float sliceRowStep(float height, int rows) {
    if (rows <= 0) {
      return 30f;
    }
    return Math.max(28f, Math.min(36f, (height - 42f) / rows));
  }

  private static OrdersDashboardContentV1.ActionV1 disabledPrimary(
      OrdersInspectorContentV1 content) {
    return new OrdersDashboardContentV1.ActionV1(
        "cancel-selected-order",
        content.history() ? "只读" : "撤单",
        false,
        false,
        OrdersDashboardContentV1.ToneV1.MUTED,
        () -> {});
  }

  private static OrdersDashboardContentV1.ActionV1 disabledSecondary(
      OrdersInspectorContentV1 content) {
    return new OrdersDashboardContentV1.ActionV1(
        "view-selected-order-company",
        "查看公司",
        false,
        false,
        OrdersDashboardContentV1.ToneV1.ACCENT,
        () -> {});
  }

  private static Button actionButton(OrdersDashboardContentV1.ActionV1 action) {
    int textColor = action.tone().argb(UiTheme.defaults().colors());
    Button button =
        new Button(
            UiStyle.of().padding(5),
            action.label(),
            UiTextStyle.singleLine("default12bold", 16).alignment(UiTextAlignment.CENTER),
            textColor,
            textColor,
            ignored -> {
              action.activation().run();
              return true;
            },
            true);
    button.setEnabled(action.enabled());
    button.setSelected(action.selected());
    UiProductionDataChainV1.bindControl(button, action.id());
    return button;
  }

  private static AccountDashboardUiSupportV1.PreparedText textLeft(
      String value, String font, int lineHeight) {
    return AccountDashboardUiSupportV1.left(value, font, lineHeight);
  }

  private static AccountDashboardUiSupportV1.PreparedText textRight(
      String value, String font, int lineHeight) {
    return AccountDashboardUiSupportV1.right(value, font, lineHeight);
  }

  private static AccountDashboardUiSupportV1.PreparedText textCenter(
      String value, String font, int lineHeight) {
    return AccountDashboardUiSupportV1.center(value, font, lineHeight);
  }

  private static float clamp(float value, float minimum, float maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }
}
