/*
 * 职责：把 PriceChartContentV1 组合为周期/控制按钮、自选按钮、读数和 retained K 线画布的共享页面。
 * 输入/输出：不可变图表规格输出单一 UiRoot 子树、稳定焦点顺序和局部视口画布。
 * 不变量：按钮、标题行与画布不重叠；左侧周期组和右侧控制组不足时自动换行；空内容显示明确状态。
 * 边界：不读取运行时或业务状态，不执行交易，也不创建第二套坐标轴、命中或绘制路径。
 * 失败语义：非正尺寸、重复动作 ID 或非法内容在构造期拒绝；禁用动作不接收输入。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 运行时和 Java2D 预览共同消费的 retained K 线页面。 */
public final class PriceChartViewV1 extends UiContainer {
  private static final int SIDE_PADDING = 12;
  private static final int TOOLBAR_TOP_INSET = 12;
  private static final int TOOLBAR_PLATE_PADDING_X = 6;
  private static final int TOOLBAR_PLATE_PADDING_TOP = 6;
  private static final int TOOLBAR_PLATE_PADDING_BOTTOM = 6;
  private static final int TOOLBAR_CAPTION_HEIGHT = 14;
  private static final int TOOLBAR_CAPTION_GAP = 4;
  private static final int TOOLBAR_BUTTON_HEIGHT = 24;
  private static final int TOOLBAR_PLATE_HEIGHT =
      TOOLBAR_PLATE_PADDING_TOP
          + TOOLBAR_CAPTION_HEIGHT
          + TOOLBAR_CAPTION_GAP
          + TOOLBAR_BUTTON_HEIGHT
          + TOOLBAR_PLATE_PADDING_BOTTOM;
  private static final int TOOLBAR_ROW_GAP = 8;
  private static final int TOOLBAR_GAP = 4;
  private static final int HEADER_ROW_HEIGHT = 24;
  private static final int MIN_BUTTON_WIDTH = 48;

  private final int width;
  private final int height;
  private final PriceChartContentV1 content;
  private final List<Button> toolbarButtons;
  private final List<Button> leftButtons;
  private final List<Button> rightButtons;
  private final Map<String, Button> actions;
  private final Button watchlistButton;
  private final PriceChartCanvasV1 canvas;
  private final Text emptyText;
  private final UiSlidingSelectionV1 leftSelectionHighlight = new UiSlidingSelectionV1();
  private int pendingLeftFromIndex = -1;
  private long pendingLeftStartNanos = Long.MIN_VALUE;
  private UiRect leftPlate = UiRect.EMPTY;
  private UiRect rightPlate = UiRect.EMPTY;
  private UiRect leftCaptionBounds = UiRect.EMPTY;
  private UiRect rightCaptionBounds = UiRect.EMPTY;

  /** 使用已验证的图表内容构建完整 retained 树。 */
  public PriceChartViewV1(int width, int height, PriceChartContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("price chart view requires positive size");
    }
    PriceChartContentV1 checked = Objects.requireNonNull(content, "content");
    this.content = checked;
    this.width = width;
    this.height = height;
    UiProductionDataChainV1.bindField(this, "chart.visible.window");
    UiProductionDataChainV1.bindField(this, "chart.total_count");
    UiProductionDataChainV1.bindField(this, "chart.visible_count");
    UiProductionDataChainV1.bindField(this, "chart.mode");
    UiProductionDataChainV1.bindField(this, "chart.indicator");
    UiProductionDataChainV1.bindField(this, "chart.viewport");
    actions = new LinkedHashMap<String, Button>();
    toolbarButtons = new ArrayList<Button>();
    leftButtons = new ArrayList<Button>();
    rightButtons = new ArrayList<Button>();
    for (PriceChartContentV1.ActionV1 action : checked.actions()) {
      Button button = createButton(action);
      button.setGrouped(true);
      toolbarButtons.add(button);
      if (action.alignment() == PriceChartContentV1.AlignmentV1.LEFT) {
        button.setSelectionFillSuppressed(true);
        leftButtons.add(button);
      } else {
        rightButtons.add(button);
      }
      if (actions.put(action.id(), button) != null) {
        throw new IllegalArgumentException("duplicate chart action id: " + action.id());
      }
    }
    watchlistButton =
        checked.watchlistAction() == null ? null : createButton(checked.watchlistAction());
    if (watchlistButton != null
        && actions.put(checked.watchlistAction().id(), watchlistButton) != null) {
      throw new IllegalArgumentException(
          "duplicate chart action id: " + checked.watchlistAction().id());
    }
    if (watchlistButton != null) {
      UiProductionDataChainV1.bindField(this, "watchlist.preferences");
      UiProductionDataChainV1.bindField(this, "market.watchlist.rows");
    }
    for (Button button : toolbarButtons) {
      addChild(button);
    }
    if (watchlistButton != null) {
      addChild(watchlistButton);
    }
    if (checked.candles().isEmpty()) {
      canvas = null;
      emptyText =
          new Text(
              UiStyle.of().fillWidth(true),
              checked.emptyMessage(),
              UiTextStyle.singleLine("default", 14).wrap(true, 8).ellipsize(false).lineGap(1),
              UiTheme.defaults().colors().mutedText(),
              1f);
      addChild(emptyText);
    } else {
      canvas = new PriceChartCanvasV1(checked);
      UiProductionDataChainV1.bindControl(canvas, "@chart-canvas");
      emptyText = null;
      addChild(canvas);
    }
  }

  public List<Button> toolbarButtons() {
    return Collections.unmodifiableList(new ArrayList<Button>(toolbarButtons));
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the action button and callers inspect retained state.")
  public Button action(String id) {
    Button button = actions.get(id);
    if (button == null) {
      throw new IllegalArgumentException("unknown chart action: " + id);
    }
    return button;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the optional watchlist button.")
  public Button watchlistButton() {
    return watchlistButton;
  }

  /** 图表重建时延续周期组上一选中项的滑动起点。 */
  public void setLeftSelectionSlide(int previousIndex, long startNanos) {
    pendingLeftFromIndex =
        previousIndex >= 0 && previousIndex < leftButtons.size() ? previousIndex : -1;
    pendingLeftStartNanos = startNanos;
    invalidate(bounds());
  }

  @Override
  boolean hasTransientAnimation(long nowNanos) {
    return leftSelectionHighlight.hasTransientAnimation(nowNanos)
        || super.hasTransientAnimation(nowNanos);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the retained chart canvas.")
  public PriceChartCanvasV1 canvas() {
    return canvas;
  }

  UiRect leftToolbarPlateBounds() {
    return leftPlate;
  }

  UiRect rightToolbarPlateBounds() {
    return rightPlate;
  }

  UiRect leftToolbarCaptionBounds() {
    return leftCaptionBounds;
  }

  UiRect rightToolbarCaptionBounds() {
    return rightCaptionBounds;
  }

  public List<UiNode> focusTargets() {
    List<UiNode> result = new ArrayList<UiNode>(toolbarButtons.size() + 1);
    result.addAll(toolbarButtons);
    if (watchlistButton != null) {
      result.add(watchlistButton);
    }
    return Collections.unmodifiableList(result);
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, height);
  }

  @Override
  public void paint(UiRenderContext context) {
    paintToolbarPlates(context);
    super.paint(context);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int viewWidth = Math.max(1, Math.round(assignedBounds.width()));
    int viewHeight = Math.max(1, Math.round(assignedBounds.height()));
    leftPlate = UiRect.EMPTY;
    rightPlate = UiRect.EMPTY;
    leftCaptionBounds = UiRect.EMPTY;
    rightCaptionBounds = UiRect.EMPTY;
    int toolbarHeight = layoutToolbar(viewWidth, context);
    int headerTop = toolbarHeight;
    if (watchlistButton != null) {
      int watchlistWidth =
          Math.round(preferredWidth(watchlistButton, context, viewWidth - SIDE_PADDING * 2));
      UiLayoutPass.layoutChild(
          watchlistButton,
          UiRect.of(
              Math.max(SIDE_PADDING, viewWidth - SIDE_PADDING - watchlistWidth),
              headerTop + 1,
              watchlistWidth,
              TOOLBAR_BUTTON_HEIGHT),
          context);
    }
    int contentTop = headerTop + HEADER_ROW_HEIGHT;
    int contentHeight = Math.max(0, viewHeight - contentTop);
    UiRect contentBounds =
        contentHeight <= 0
            ? UiRect.EMPTY
            : UiRect.of(
                SIDE_PADDING, contentTop, Math.max(1, viewWidth - SIDE_PADDING * 2), contentHeight);
    if (canvas != null) {
      UiLayoutPass.layoutChild(canvas, contentBounds, context);
    } else if (emptyText != null) {
      UiLayoutPass.layoutChild(
          emptyText,
          contentHeight <= 0
              ? UiRect.EMPTY
              : UiRect.of(
                  SIDE_PADDING,
                  contentTop + 8,
                  Math.max(1, viewWidth - SIDE_PADDING * 2),
                  Math.max(1, contentHeight - 8)),
          context);
    }
  }

  private int layoutToolbar(int viewWidth, UiTextMeasureContext context) {
    if (toolbarButtons.isEmpty()) {
      return 0;
    }
    int available = Math.max(1, viewWidth - SIDE_PADDING * 2);
    List<Float> leftWidths = preferredWidths(leftButtons, context, available);
    List<Float> rightWidths = preferredWidths(rightButtons, context, available);
    float leftTotal = totalWidth(leftWidths);
    float rightTotal = totalWidth(rightWidths);
    boolean singleRow =
        leftButtons.isEmpty()
            || rightButtons.isEmpty()
            || leftTotal + TOOLBAR_GAP + rightTotal <= available;
    int plateTop = TOOLBAR_TOP_INSET;
    if (singleRow) {
      layoutLeftRow(leftButtons, leftWidths, SIDE_PADDING, plateTop, context);
      layoutRightRow(rightButtons, rightWidths, viewWidth - SIDE_PADDING, plateTop, context);
      leftPlate = rowPlate(union(leftButtons));
      rightPlate = rowPlate(union(rightButtons));
      leftCaptionBounds = captionBounds(leftPlate);
      rightCaptionBounds = captionBounds(rightPlate);
      return TOOLBAR_TOP_INSET + TOOLBAR_PLATE_HEIGHT;
    }
    int plateBottom = TOOLBAR_TOP_INSET;
    if (!leftButtons.isEmpty()) {
      layoutLeftRow(leftButtons, leftWidths, SIDE_PADDING, plateTop, context);
      leftPlate = rowPlate(union(leftButtons));
      leftCaptionBounds = captionBounds(leftPlate);
      plateBottom = Math.round(leftPlate.bottom());
      plateTop = plateBottom + TOOLBAR_ROW_GAP;
    }
    if (!rightButtons.isEmpty()) {
      layoutLeftRow(rightButtons, rightWidths, SIDE_PADDING, plateTop, context);
      rightPlate = rowPlate(union(rightButtons));
      rightCaptionBounds = captionBounds(rightPlate);
      plateBottom = Math.round(rightPlate.bottom());
    }
    return Math.max(TOOLBAR_TOP_INSET + TOOLBAR_PLATE_HEIGHT, plateBottom);
  }

  private void paintToolbarPlates(UiRenderContext context) {
    UiTheme.Colors colors = context.theme().colors();
    float radius = UiRoundedGlassPaintV1.controlRadius(context);
    if (leftPlate.isPositive()) {
      // 扁平分组轨道：浅灰圆角底承载同组选项，选中态由内部按钮自己表达。
      UiRoundedGlassPaintV1.groove(context, leftPlate, radius);
      drawCaption(context, content.leftToolbarCaption(), leftCaptionBounds, colors.mutedText());
      paintLeftSelection(context, radius);
    }
    if (rightPlate.isPositive()) {
      UiRoundedGlassPaintV1.groove(context, rightPlate, radius);
      drawCaption(context, content.rightToolbarCaption(), rightCaptionBounds, colors.mutedText());
    }
  }

  private void paintLeftSelection(UiRenderContext context, float radius) {
    Button selected = selectedLeftButton();
    if (selected == null) {
      leftSelectionHighlight.reset();
      pendingLeftFromIndex = -1;
      pendingLeftStartNanos = Long.MIN_VALUE;
      return;
    }
    int fill = context.theme().colors().focus();
    UiRect target = groupedSurface(selected.bounds());
    boolean animating;
    if (pendingLeftFromIndex >= 0
        && pendingLeftFromIndex < leftButtons.size()
        && leftButtons.get(pendingLeftFromIndex) != selected) {
      UiRect from = groupedSurface(leftButtons.get(pendingLeftFromIndex).bounds());
      animating =
          leftSelectionHighlight.paintTransition(
              context, selected, from, target, pendingLeftStartNanos, radius, fill, 0.97f);
      if (!animating) {
        pendingLeftFromIndex = -1;
        pendingLeftStartNanos = Long.MIN_VALUE;
      }
    } else {
      pendingLeftFromIndex = -1;
      pendingLeftStartNanos = Long.MIN_VALUE;
      animating = leftSelectionHighlight.paint(context, selected, target, radius, fill, 0.97f);
    }
    if (animating) {
      invalidate(bounds());
    }
  }

  private Button selectedLeftButton() {
    for (Button button : leftButtons) {
      if (button.isSelected() && button.isEnabled()) {
        return button;
      }
    }
    return null;
  }

  private static UiRect groupedSurface(UiRect bounds) {
    return UiRect.of(
        bounds.x() + 2f,
        bounds.y() + 2f,
        Math.max(1f, bounds.width() - 4f),
        Math.max(1f, bounds.height() - 4f));
  }

  private static UiRect union(List<Button> buttons) {
    if (buttons.isEmpty()) {
      return UiRect.EMPTY;
    }
    float left = Float.POSITIVE_INFINITY;
    float top = Float.POSITIVE_INFINITY;
    float right = Float.NEGATIVE_INFINITY;
    float bottom = Float.NEGATIVE_INFINITY;
    for (Button button : buttons) {
      UiRect bounds = button.bounds();
      if (!bounds.isPositive()) {
        continue;
      }
      left = Math.min(left, bounds.x());
      top = Math.min(top, bounds.y());
      right = Math.max(right, bounds.right());
      bottom = Math.max(bottom, bounds.bottom());
    }
    return Float.isFinite(left) ? UiRect.of(left, top, right - left, bottom - top) : UiRect.EMPTY;
  }

  private static UiRect rowPlate(UiRect buttonUnion) {
    if (!buttonUnion.isPositive()) {
      return UiRect.EMPTY;
    }
    float x = Math.max(0f, buttonUnion.x() - TOOLBAR_PLATE_PADDING_X);
    float y =
        Math.max(
            0f,
            buttonUnion.y()
                - TOOLBAR_PLATE_PADDING_TOP
                - TOOLBAR_CAPTION_HEIGHT
                - TOOLBAR_CAPTION_GAP);
    float right = buttonUnion.right() + TOOLBAR_PLATE_PADDING_X;
    float height =
        TOOLBAR_PLATE_PADDING_TOP
            + TOOLBAR_CAPTION_HEIGHT
            + TOOLBAR_CAPTION_GAP
            + buttonUnion.height()
            + TOOLBAR_PLATE_PADDING_BOTTOM;
    return UiRect.of(x, y, Math.max(1f, right - x), Math.max(1f, height));
  }

  private static UiRect captionBounds(UiRect plate) {
    if (!plate.isPositive()) {
      return UiRect.EMPTY;
    }
    return UiRect.of(
        plate.x() + TOOLBAR_PLATE_PADDING_X,
        plate.y() + TOOLBAR_PLATE_PADDING_TOP,
        Math.max(1f, plate.width() - TOOLBAR_PLATE_PADDING_X * 2f),
        TOOLBAR_CAPTION_HEIGHT);
  }

  private static void drawCaption(UiRenderContext context, String text, UiRect bounds, int argb) {
    if (text == null || text.isEmpty() || !bounds.isPositive()) {
      return;
    }
    String fitted = fitLine(context, text, "default", bounds.width());
    if (fitted.isEmpty()) {
      return;
    }
    context.pushClip(bounds);
    try {
      context.drawText(fitted, bounds, "default", argb, 1f, UiTextAlignment.LEFT);
    } finally {
      context.popClip();
    }
  }

  private static String fitLine(
      UiRenderContext context, String text, String font, float maximumWidth) {
    if (context.textWidth(text, font) <= maximumWidth) {
      return text;
    }
    String ellipsis = "...";
    if (context.textWidth(ellipsis, font) >= maximumWidth) {
      return "";
    }
    int end = text.length();
    while (end > 0) {
      end = text.offsetByCodePoints(end, -1);
      String candidate = text.substring(0, end) + ellipsis;
      if (context.textWidth(candidate, font) <= maximumWidth) {
        return candidate;
      }
    }
    return ellipsis;
  }

  private void layoutLeftRow(
      List<Button> buttons,
      List<Float> widths,
      float startX,
      int plateTop,
      UiTextMeasureContext context) {
    if (buttons.isEmpty()) {
      return;
    }
    int buttonTop =
        plateTop + TOOLBAR_PLATE_PADDING_TOP + TOOLBAR_CAPTION_HEIGHT + TOOLBAR_CAPTION_GAP;
    float cursor = startX;
    for (int index = 0; index < buttons.size(); index++) {
      float buttonWidth = widths.get(index).floatValue();
      UiLayoutPass.layoutChild(
          buttons.get(index),
          UiRect.of(
              Math.round(cursor),
              buttonTop,
              Math.max(1, Math.round(buttonWidth)),
              TOOLBAR_BUTTON_HEIGHT),
          context);
      cursor += buttonWidth + TOOLBAR_GAP;
    }
  }

  private void layoutRightRow(
      List<Button> buttons,
      List<Float> widths,
      float rightEdge,
      int plateTop,
      UiTextMeasureContext context) {
    if (buttons.isEmpty()) {
      return;
    }
    int buttonTop =
        plateTop + TOOLBAR_PLATE_PADDING_TOP + TOOLBAR_CAPTION_HEIGHT + TOOLBAR_CAPTION_GAP;
    float cursor = rightEdge;
    for (int index = 0; index < buttons.size(); index++) {
      float buttonWidth = widths.get(index).floatValue();
      cursor -= buttonWidth;
      UiLayoutPass.layoutChild(
          buttons.get(index),
          UiRect.of(
              Math.max(SIDE_PADDING, Math.round(cursor)),
              buttonTop,
              Math.max(1, Math.round(buttonWidth)),
              TOOLBAR_BUTTON_HEIGHT),
          context);
      cursor -= TOOLBAR_GAP;
    }
  }

  private static List<Float> preferredWidths(
      List<Button> buttons, UiTextMeasureContext context, int available) {
    List<Float> result = new ArrayList<Float>(buttons.size());
    for (Button button : buttons) {
      result.add(Float.valueOf(preferredWidth(button, context, available)));
    }
    return result;
  }

  private static float preferredWidth(Button button, UiTextMeasureContext context, int available) {
    MeasureResult measured =
        button.measure(
            MeasureSpec.unspecified(), MeasureSpec.exactly(TOOLBAR_BUTTON_HEIGHT), context);
    return Math.min(Math.max(1, available), Math.max(MIN_BUTTON_WIDTH, measured.width()));
  }

  private static float totalWidth(List<Float> widths) {
    float total = 0f;
    for (int index = 0; index < widths.size(); index++) {
      total += widths.get(index).floatValue();
      if (index > 0) {
        total += TOOLBAR_GAP;
      }
    }
    return total;
  }

  private static Button createButton(PriceChartContentV1.ActionV1 action) {
    Button button =
        new Button(
            UiStyle.of().height(TOOLBAR_BUTTON_HEIGHT).padding(6),
            action.label(),
            UiTextStyle.singleLine("insignia15LTaa", 14)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 2)
                .ellipsize(false),
            action.tone().argb(),
            action.tone().argb(),
            ignored -> {
              action.activation().run();
              return true;
            });
    button.setEnabled(action.enabled());
    button.setSelected(action.selected());
    UiProductionDataChainV1.bindControl(button, action.id());
    return button;
  }
}
