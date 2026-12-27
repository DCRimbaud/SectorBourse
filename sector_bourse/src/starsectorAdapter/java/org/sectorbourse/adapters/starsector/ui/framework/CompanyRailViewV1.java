/*
 * 职责：把 CompanyRailContentV1 组合为搜索框、应用按钮、筛选按钮、清除、分页、列头和可见公司行。
 * 输入/输出：固定宽高与不可变内容输出单一 UiRoot 子树、当前焦点顺序和可原地更新的动态行内容。
 * 不变量：搜索框实例与回调生命周期稳定；行槽固定；名称/状态列不重叠；点击外部由宿主释放搜索焦点。
 * 边界：不读取运行时、不执行搜索/筛选/选择，不使用 Tooltip 按钮、标签列或预览直绘。
 * 失败语义：非正尺寸在构造期拒绝；搜索身份变化时 updateContent 拒绝并要求宿主重建整棵树。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;

/** 运行时公司页左栏与 Java2D 示意共同消费的 retained 轨道。 */
public final class CompanyRailViewV1 extends UiContainer {
  private static final int SIDE_PADDING = 10;
  private static final int HEADER_TOP = 6;
  private static final int HEADER_HEIGHT = 20;
  private static final int SEARCH_TOP = 28;
  private static final int SEARCH_HEIGHT = 24;
  private static final int FILTER_TOP = 56;
  private static final int FILTER_HEIGHT = 22;
  private static final int CLEAR_TOP = 82;
  private static final int CLEAR_HEIGHT = 20;
  private static final int COLUMN_HEIGHT = 18;
  private static final int ROW_STRIDE = 24;
  private static final int ROW_HEIGHT = 22;
  private static final int PAGER_BUTTON_WIDTH = 20;
  private static final int PAGER_TEXT_WIDTH = 36;
  private static final int CONTROL_GAP = 4;
  private static final int MAX_FILTERS = 3;
  private static final int MAX_ROWS = 64;
  private static final String TITLE_FONT = "insignia15LTaa";
  private static final String BODY_FONT = "default";

  private final int width;
  private final int height;
  private final TradingTextFieldV1 searchField;
  private final Button applyButton;
  private final List<Button> filterButtons;
  private final Button clearButton;
  private final Button previousButton;
  private final Button nextButton;
  private final List<Button> rowButtons;
  private final int rowPoolSize;
  private CompanyRailContentV1 content;
  private UiRect titleBounds = UiRect.EMPTY;
  private UiRect countBounds = UiRect.EMPTY;
  private UiRect pagerTextBounds = UiRect.EMPTY;
  private UiRect nameHeaderBounds = UiRect.EMPTY;
  private UiRect statusHeaderBounds = UiRect.EMPTY;
  private UiRect emptyMessageBounds = UiRect.EMPTY;
  private String hoveredRowId = "";
  private int rowsBottom;

  public CompanyRailViewV1(int width, int height, CompanyRailContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("company rail requires positive width and height");
    }
    this.width = width;
    this.height = height;
    this.content = Objects.requireNonNull(content, "content");
    UiProductionDataChainV1.bindField(this, "company.rail.rows");
    UiProductionDataChainV1.bindField(this, "company.rail.total_count");
    UiProductionDataChainV1.bindField(this, "company.rail.visible_count");
    UiProductionDataChainV1.bindField(this, "company.rail.search");
    rowPoolSize = Math.max(1, Math.min(MAX_ROWS, rowCapacity(height, false)));
    List<Button> createdRows = new ArrayList<Button>(rowPoolSize);
    for (int index = 0; index < rowPoolSize; index++) {
      final int slot = index;
      Button rowButton =
          new Button(
              UiStyle.of(),
              "",
              UiTextStyle.singleLine(BODY_FONT, 12).ellipsize(false),
              UiTheme.defaults().colors().text(),
              ignored -> {
                CompanyRailContentV1.RowV1 row = rowAt(slot);
                if (row == null) {
                  return false;
                }
                row.activation().run();
                return true;
              },
              false);
      rowButton.setEnabled(false);
      UiProductionDataChainV1.bindControl(rowButton, "@company-row-select");
      createdRows.add(rowButton);
      addChild(rowButton);
    }
    rowButtons = Collections.unmodifiableList(createdRows);

    CompanyRailContentV1.SearchV1 search = content.search();
    TextInputStateV1 searchState =
        new TextInputStateV1(
            search.initialText(),
            CompanyRailContentV1.MAXIMUM_SEARCH_CODE_POINTS,
            TextInputStateV1.ModeV1.TEXT);
    searchState.blur();
    searchField =
        new TradingTextFieldV1(
            UiStyle.of().height(SEARCH_HEIGHT).padding(4),
            searchState,
            search.placeholder(),
            UiTextStyle.singleLine(BODY_FONT, 12),
            search.changed(),
            search.submitted(),
            search.cancelled());
    UiProductionDataChainV1.bindControl(searchField, "company-rail-search");
    addChild(searchField);
    applyButton =
        createControlButton(
            search.applyLabel(),
            SEARCH_HEIGHT,
            UiTheme.defaults().colors().info(),
            ignored -> {
              this.content.search().applyActivation().run();
              return true;
            });
    applyButton.setEnabled(search.applyEnabled());
    UiProductionDataChainV1.bindControl(applyButton, "@company-search-apply");
    addChild(applyButton);

    List<Button> createdFilters = new ArrayList<Button>(MAX_FILTERS);
    for (int index = 0; index < MAX_FILTERS; index++) {
      final int slot = index;
      Button button =
          createFilterButton(
              "",
              FILTER_HEIGHT,
              UiTheme.defaults().colors().mutedText(),
              ignored -> {
                CompanyRailContentV1.ActionV1 action = filterAt(slot);
                if (action == null || !action.enabled()) {
                  return false;
                }
                action.activation().run();
                return true;
              });
      button.setGrouped(true);
      CompanyRailContentV1.ActionV1 filterAction = filterAt(index);
      if (filterAction != null) {
        UiProductionDataChainV1.bindControl(button, filterAction.id());
      }
      createdFilters.add(button);
      addChild(button);
    }
    filterButtons = Collections.unmodifiableList(createdFilters);
    clearButton =
        createControlButton(
            "",
            CLEAR_HEIGHT,
            UiTheme.defaults().colors().info(),
            ignored -> {
              CompanyRailContentV1.ActionV1 action = this.content.clearAction();
              if (action == null || !action.enabled()) {
                return false;
              }
              action.activation().run();
              return true;
            });
    UiProductionDataChainV1.bindControl(clearButton, "company-clear-filters");
    addChild(clearButton);
    previousButton =
        createControlButton(
            "<",
            ROW_HEIGHT,
            UiTheme.defaults().colors().info(),
            ignored -> {
              CompanyRailContentV1.PagerV1 pager = this.content.pager();
              if (pager == null || !pager.previousEnabled()) {
                return false;
              }
              pager.previousActivation().run();
              return true;
            });
    nextButton =
        createControlButton(
            ">",
            ROW_HEIGHT,
            UiTheme.defaults().colors().info(),
            ignored -> {
              CompanyRailContentV1.PagerV1 pager = this.content.pager();
              if (pager == null || !pager.nextEnabled()) {
                return false;
              }
              pager.nextActivation().run();
              return true;
            });
    UiProductionDataChainV1.bindControl(previousButton, "@company-page-previous");
    UiProductionDataChainV1.bindControl(nextButton, "@company-page-next");
    addChild(previousButton);
    addChild(nextButton);
    configureControls();
  }

  /** 共享可见行预算；宿主分页与视图布局使用同一公式。 */
  public static int rowCapacity(int height, boolean clearActionVisible) {
    int headerTop =
        clearActionVisible
            ? CLEAR_TOP + CLEAR_HEIGHT + CONTROL_GAP
            : FILTER_TOP + FILTER_HEIGHT + CONTROL_GAP;
    int rowsTop = headerTop + COLUMN_HEIGHT + CONTROL_GAP;
    return Math.max(1, Math.min(MAX_ROWS, (height - rowsTop - 6) / ROW_STRIDE));
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the retained search field used by its root focus contract.")
  public TradingTextFieldV1 searchField() {
    return searchField;
  }

  public String searchText() {
    return searchField.text();
  }

  /** 程序化同步外部清空，不触发用户 changed 回调。 */
  public void setSearchText(String value) {
    searchField.setText(value == null ? "" : value);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the retained apply button used by its root focus contract.")
  public Button applyButton() {
    return applyButton;
  }

  public Button filterButton(int index) {
    if (index < 0 || index >= filterButtons.size()) {
      throw new IllegalArgumentException("unknown company rail filter index: " + index);
    }
    return filterButtons.get(index);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the retained clear button used by its root focus contract.")
  public Button clearButton() {
    return clearButton;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the retained pager buttons used by its root focus contract.")
  public Button previousButton() {
    return previousButton;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the retained pager buttons used by its root focus contract.")
  public Button nextButton() {
    return nextButton;
  }

  public Button rowButton(int index) {
    if (index < 0 || index >= rowButtons.size()) {
      throw new IllegalArgumentException("unknown company rail row slot: " + index);
    }
    return rowButtons.get(index);
  }

  public int rowPoolSize() {
    return rowPoolSize;
  }

  /** 返回当前实际可见/可用的焦点目标，宿主在原地更新内容后重新登记。 */
  public List<UiNode> focusTargets() {
    List<UiNode> targets = new ArrayList<UiNode>();
    targets.add(searchField);
    targets.add(applyButton);
    for (int index = 0; index < content.filters().size(); index++) {
      targets.add(filterButtons.get(index));
    }
    if (content.clearAction() != null) {
      targets.add(clearButton);
    }
    int visibleRows =
        Math.min(
            content.rows().size(),
            Math.min(rowButtons.size(), rowCapacity(height, content.clearAction() != null)));
    for (int index = 0; index < visibleRows; index++) {
      targets.add(rowButtons.get(index));
    }
    if (content.pager() != null) {
      targets.add(previousButton);
      targets.add(nextButton);
    }
    return Collections.unmodifiableList(targets);
  }

  /**
   * 原地替换动态行、筛选标签、清除行和分页状态；不替换搜索框，也不重置输入焦点。
   *
   * @return 搜索规格身份不一致时返回 false，要求宿主重建整棵树
   */
  public boolean updateContent(CompanyRailContentV1 next) {
    CompanyRailContentV1 checked = Objects.requireNonNull(next, "next");
    if (!content.search().id().equals(checked.search().id())) {
      return false;
    }
    content = checked;
    configureControls();
    invalidateLayout();
    return true;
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
    int originX = Math.round(assignedBounds.x());
    int originY = Math.round(assignedBounds.y());
    int viewWidth = Math.max(1, Math.round(assignedBounds.width()));
    int viewHeight = Math.max(1, Math.round(assignedBounds.height()));
    clearBounds();
    int contentRight = originX + viewWidth - SIDE_PADDING;

    int headerRight = contentRight;
    CompanyRailContentV1.PagerV1 pager = content.pager();
    if (pager != null) {
      int nextX = contentRight - PAGER_BUTTON_WIDTH;
      int pagerTextX = nextX - CONTROL_GAP - PAGER_TEXT_WIDTH;
      int previousX = pagerTextX - CONTROL_GAP - PAGER_BUTTON_WIDTH;
      UiLayoutPass.layoutChild(
          nextButton, UiRect.of(nextX, originY + 4, PAGER_BUTTON_WIDTH, ROW_HEIGHT), context);
      UiLayoutPass.layoutChild(
          previousButton,
          UiRect.of(previousX, originY + 4, PAGER_BUTTON_WIDTH, ROW_HEIGHT),
          context);
      pagerTextBounds =
          UiRect.of(pagerTextX, originY + HEADER_TOP, PAGER_TEXT_WIDTH, HEADER_HEIGHT);
      headerRight = previousX - 6;
    } else {
      UiLayoutPass.layoutChild(previousButton, UiRect.EMPTY, context);
      UiLayoutPass.layoutChild(nextButton, UiRect.EMPTY, context);
    }

    int countTextWidth =
        content.countText().isEmpty()
            ? 0
            : Math.round(context.textWidth(content.countText(), BODY_FONT));
    int countWidth = countTextWidth == 0 ? 0 : Math.min(84, Math.max(28, countTextWidth + 4));
    int countLeft = Math.max(originX + SIDE_PADDING, headerRight - countWidth);
    if (countWidth > 0) {
      countBounds = UiRect.of(countLeft, originY + HEADER_TOP, countWidth, HEADER_HEIGHT);
    }
    int titleRight = countWidth > 0 ? countLeft - 6 : headerRight;
    titleBounds =
        UiRect.of(
            originX + SIDE_PADDING,
            originY + HEADER_TOP,
            Math.max(1, titleRight - originX - SIDE_PADDING),
            HEADER_HEIGHT);

    int available = Math.max(1, viewWidth - SIDE_PADDING * 2);
    int applyWidth =
        Math.max(
            44,
            Math.min(
                76,
                applyButton
                    .measure(MeasureSpec.unspecified(), MeasureSpec.exactly(SEARCH_HEIGHT), context)
                    .width()));
    int searchWidth = Math.max(1, available - applyWidth - CONTROL_GAP);
    UiLayoutPass.layoutChild(
        searchField,
        UiRect.of(originX + SIDE_PADDING, originY + SEARCH_TOP, searchWidth, SEARCH_HEIGHT),
        context);
    UiLayoutPass.layoutChild(
        applyButton,
        UiRect.of(
            originX + SIDE_PADDING + searchWidth + CONTROL_GAP,
            originY + SEARCH_TOP,
            applyWidth,
            SEARCH_HEIGHT),
        context);

    int filterCount = Math.min(MAX_FILTERS, content.filters().size());
    if (filterCount > 0) {
      int filterGapTotal = CONTROL_GAP * Math.max(0, filterCount - 1);
      int filterWidth = Math.max(1, (available - filterGapTotal) / filterCount);
      int filterX = originX + SIDE_PADDING;
      for (int index = 0; index < filterCount; index++) {
        int widthForSlot =
            index == filterCount - 1
                ? Math.max(1, originX + viewWidth - SIDE_PADDING - filterX)
                : filterWidth;
        UiLayoutPass.layoutChild(
            filterButtons.get(index),
            UiRect.of(filterX, originY + FILTER_TOP, widthForSlot, FILTER_HEIGHT),
            context);
        filterX += widthForSlot + CONTROL_GAP;
      }
    }
    for (int index = filterCount; index < filterButtons.size(); index++) {
      UiLayoutPass.layoutChild(filterButtons.get(index), UiRect.EMPTY, context);
    }

    boolean clearVisible = content.clearAction() != null;
    if (clearVisible) {
      int clearWidth = Math.min(88, Math.max(48, Math.round(viewWidth * 0.32f)));
      UiLayoutPass.layoutChild(
          clearButton,
          UiRect.of(originX + SIDE_PADDING, originY + CLEAR_TOP, clearWidth, CLEAR_HEIGHT),
          context);
    } else {
      UiLayoutPass.layoutChild(clearButton, UiRect.EMPTY, context);
    }

    int headerTop =
        clearVisible
            ? CLEAR_TOP + CLEAR_HEIGHT + CONTROL_GAP
            : FILTER_TOP + FILTER_HEIGHT + CONTROL_GAP;
    int statusWidth =
        Math.min(82, Math.max(52, Math.round((viewWidth - SIDE_PADDING * 2) * 0.27f)));
    int statusLeft = contentRight - statusWidth;
    int nameLeft = originX + SIDE_PADDING;
    int nameWidth = Math.max(1, statusLeft - 6 - nameLeft);
    nameHeaderBounds = UiRect.of(nameLeft, originY + headerTop, nameWidth, COLUMN_HEIGHT);
    statusHeaderBounds = UiRect.of(statusLeft, originY + headerTop, statusWidth, COLUMN_HEIGHT);

    int rowsTop = originY + headerTop + COLUMN_HEIGHT + CONTROL_GAP;
    int capacity =
        Math.min(
            content.rows().size(),
            Math.min(rowButtons.size(), rowCapacity(viewHeight, clearVisible)));
    rowsBottom = rowsTop + capacity * ROW_STRIDE;
    for (int index = 0; index < rowButtons.size(); index++) {
      Button rowButton = rowButtons.get(index);
      if (index >= capacity) {
        rowButton.setEnabled(false);
        UiLayoutPass.layoutChild(rowButton, UiRect.EMPTY, context);
        continue;
      }
      rowButton.setEnabled(true);
      UiLayoutPass.layoutChild(
          rowButton,
          UiRect.of(
              originX + SIDE_PADDING,
              rowsTop + index * ROW_STRIDE,
              Math.max(1, viewWidth - SIDE_PADDING * 2),
              ROW_HEIGHT),
          context);
    }
    if (content.rows().isEmpty()) {
      emptyMessageBounds =
          UiRect.of(
              originX + SIDE_PADDING,
              rowsTop + 4,
              Math.max(1, viewWidth - SIDE_PADDING * 2),
              Math.max(18, Math.min(60, viewHeight - (rowsTop - originY) - 10)));
    }
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      setHoveredRowId(rowIdAt(event.y()));
    }
    return false;
  }

  /**
   * 返回可见公司行底部之后的剩余观察窗；无行或剩余空间不足时为空矩形。
   *
   * <p>真实筛选结果变多时行区自然下探，舷窗随之收缩并在低于最小高度时隐藏。
   */
  public UiRect portholeBounds() {
    if (!bounds().isPositive() || rowsBottom <= 0 || content.rows().isEmpty()) {
      return UiRect.EMPTY;
    }
    TradingWorkstationLayoutV1.Bounds remaining =
        TradingWorkstationPortholeV1.remainingBelow(
            bounds().x(), bounds().y(), bounds().width(), bounds().height(), rowsBottom);
    return remaining == null
        ? UiRect.EMPTY
        : UiRect.of(remaining.x(), remaining.y(), remaining.width(), remaining.height());
  }

  @Override
  protected void onPointerExit() {
    setHoveredRowId("");
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    context.pushClip(bounds());
    try {
      UiButtonGroupTrackV1.paint(context, filterButtons, 0f);
      paintStructure(context);
      paintHeaders(context);
      paintRows(context);
      super.paint(context);
    } finally {
      context.popClip();
    }
  }

  private void configureControls() {
    CompanyRailContentV1.SearchV1 search = content.search();
    applyButton.setLabel(search.applyLabel());
    applyButton.setEnabled(search.applyEnabled());
    for (int index = 0; index < filterButtons.size(); index++) {
      CompanyRailContentV1.ActionV1 action = filterAt(index);
      Button button = filterButtons.get(index);
      if (action == null) {
        button.setEnabled(false);
        button.setSelected(false);
        continue;
      }
      button.setLabel(action.label());
      button.setEnabled(action.enabled());
      button.setSelected(action.selected());
    }
    CompanyRailContentV1.ActionV1 clear = content.clearAction();
    if (clear == null) {
      clearButton.setEnabled(false);
      clearButton.setSelected(false);
    } else {
      clearButton.setLabel(clear.label());
      clearButton.setEnabled(clear.enabled());
      clearButton.setSelected(clear.selected());
    }
    CompanyRailContentV1.PagerV1 pager = content.pager();
    previousButton.setEnabled(pager != null && pager.previousEnabled());
    nextButton.setEnabled(pager != null && pager.nextEnabled());
    hoveredRowId = "";
  }

  private void clearBounds() {
    titleBounds = UiRect.EMPTY;
    countBounds = UiRect.EMPTY;
    pagerTextBounds = UiRect.EMPTY;
    nameHeaderBounds = UiRect.EMPTY;
    statusHeaderBounds = UiRect.EMPTY;
    emptyMessageBounds = UiRect.EMPTY;
  }

  private void paintStructure(UiRenderContext context) {
    UiTheme.Colors colors = context.theme().colors();
    UiRect area = bounds();
    boolean clearVisible = content.clearAction() != null;
    int headerTop =
        clearVisible
            ? CLEAR_TOP + CLEAR_HEIGHT + CONTROL_GAP
            : FILTER_TOP + FILTER_HEIGHT + CONTROL_GAP;
    float ruleY = area.y() + headerTop + COLUMN_HEIGHT + 1f;
    context.fill(
        UiRect.of(area.x() + 8f, ruleY, Math.max(1f, area.width() - 16f), 1f),
        colors.border(),
        0.30f);
  }

  private void paintHeaders(UiRenderContext context) {
    UiTheme.Colors colors = context.theme().colors();
    if (titleBounds.isPositive() && !content.title().isEmpty()) {
      drawText(
          context, content.title(), titleBounds, TITLE_FONT, colors.text(), UiTextAlignment.LEFT);
    }
    if (countBounds.isPositive() && !content.countText().isEmpty()) {
      drawText(
          context,
          content.countText(),
          countBounds,
          BODY_FONT,
          colors.mutedText(),
          UiTextAlignment.RIGHT);
    }
    if (pagerTextBounds.isPositive()
        && content.pager() != null
        && !content.pager().pageText().isEmpty()) {
      drawText(
          context,
          content.pager().pageText(),
          pagerTextBounds,
          BODY_FONT,
          colors.mutedText(),
          UiTextAlignment.CENTER);
    }
    if (nameHeaderBounds.isPositive()) {
      drawText(
          context,
          content.nameHeader(),
          nameHeaderBounds,
          BODY_FONT,
          colors.mutedText(),
          UiTextAlignment.LEFT);
    }
    if (statusHeaderBounds.isPositive()) {
      drawText(
          context,
          content.statusHeader(),
          statusHeaderBounds,
          BODY_FONT,
          colors.mutedText(),
          UiTextAlignment.RIGHT);
    }
    if (emptyMessageBounds.isPositive() && content.rows().isEmpty()) {
      drawText(
          context,
          content.emptyMessage(),
          emptyMessageBounds,
          BODY_FONT,
          colors.mutedText(),
          UiTextAlignment.LEFT);
    }
  }

  private void paintRows(UiRenderContext context) {
    UiTheme.Colors colors = context.theme().colors();
    int visible = Math.min(content.rows().size(), rowButtons.size());
    for (int index = 0; index < visible; index++) {
      Button rowButton = rowButtons.get(index);
      if (!rowButton.bounds().isPositive()) {
        continue;
      }
      CompanyRailContentV1.RowV1 row = content.rows().get(index);
      UiRect rowRect =
          UiRect.of(
              bounds().x() + 3f,
              rowButton.bounds().y(),
              Math.max(1f, bounds().width() - 7f),
              ROW_HEIGHT);
      boolean hovered = row.id().equals(hoveredRowId);
      if (row.selected()) {
        context.fill(rowRect, colors.surfaceAlternate(), 0.74f);
        context.fill(rowRect, colors.focus(), 0.12f);
        context.fill(
            UiRect.of(rowRect.x(), rowRect.y(), 2f, rowRect.height()), colors.focus(), 0.92f);
      } else if (hovered) {
        context.fill(rowRect, colors.rail(), 0.26f);
      } else if ((index & 1) == 1) {
        context.fill(rowRect, colors.surfaceAlternate(), 0.18f);
      }
      int statusWidth =
          Math.min(82, Math.max(52, Math.round((bounds().width() - SIDE_PADDING * 2) * 0.27f)));
      int statusLeft = Math.round(bounds().right() - SIDE_PADDING - statusWidth);
      int nameLeft = Math.round(bounds().x() + SIDE_PADDING);
      int nameWidth = Math.max(1, statusLeft - 6 - nameLeft);
      int nameColor =
          row.nameColorArgb() != 0
              ? row.nameColorArgb()
              : row.selected() ? colors.focus() : colors.text();
      drawText(
          context,
          row.name(),
          UiRect.of(nameLeft, rowButton.bounds().y(), nameWidth, ROW_HEIGHT),
          BODY_FONT,
          nameColor,
          UiTextAlignment.LEFT);
      drawText(
          context,
          row.statusText(),
          UiRect.of(statusLeft, rowButton.bounds().y(), statusWidth, ROW_HEIGHT),
          BODY_FONT,
          row.statusTone().argb(),
          UiTextAlignment.RIGHT);
    }
  }

  private static Button createControlButton(
      String label, int height, int textArgb, Button.Activation activation) {
    return new Button(
        UiStyle.of().height(height).padding(3),
        label,
        UiTextStyle.singleLine(TITLE_FONT, 14)
            .alignment(UiTextAlignment.CENTER)
            .wrap(true, 1)
            .ellipsize(false),
        textArgb,
        activation);
  }

  private static Button createFilterButton(
      String label, int height, int textArgb, Button.Activation activation) {
    return new Button(
        UiStyle.of().height(height).padding(3),
        label,
        UiTextStyle.singleLine(TITLE_FONT, 14)
            .alignment(UiTextAlignment.CENTER)
            .wrap(true, 1)
            .ellipsize(true),
        textArgb,
        activation);
  }

  private static void drawText(
      UiRenderContext context,
      String text,
      UiRect bounds,
      String font,
      int argb,
      UiTextAlignment alignment) {
    if (text == null || text.isEmpty() || bounds == null || !bounds.isPositive()) {
      return;
    }
    String fitted = fitLine(context, text, font, bounds.width());
    if (fitted.isEmpty()) {
      return;
    }
    context.pushClip(bounds);
    try {
      context.drawText(fitted, bounds, font, argb, 1f, alignment);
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

  private CompanyRailContentV1.RowV1 rowAt(int index) {
    if (index < 0 || index >= content.rows().size()) {
      return null;
    }
    Button button = rowButtons.get(index);
    if (!button.isEnabled() || !button.bounds().isPositive()) {
      return null;
    }
    return content.rows().get(index);
  }

  private CompanyRailContentV1.ActionV1 filterAt(int index) {
    return index >= 0 && index < content.filters().size() ? content.filters().get(index) : null;
  }

  private String rowIdAt(float y) {
    for (int index = 0; index < rowButtons.size(); index++) {
      UiRect rowBounds = rowButtons.get(index).bounds();
      if (rowBounds.isPositive() && y >= rowBounds.y() && y < rowBounds.bottom()) {
        return content.rows().get(index).id();
      }
    }
    return "";
  }

  private void setHoveredRowId(String next) {
    String safe = next == null ? "" : next;
    if (hoveredRowId.equals(safe)) {
      return;
    }
    hoveredRowId = safe;
    invalidate(bounds());
  }
}
