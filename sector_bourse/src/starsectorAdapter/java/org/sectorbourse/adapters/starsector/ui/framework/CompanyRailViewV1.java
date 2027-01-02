/*
 * 职责：把 CompanyRailContentV1 组合为搜索框、筛选按钮、选中摘要条、可见公司行和滚动条。
 * 输入/输出：固定宽高与不可变内容输出单一 UiRoot 子树、固定行池和局部更新接口。
 * 不变量：搜索框与行槽实例稳定；行池只按可见行预算创建；选中摘要不可点击；滚轮只更新窗口。
 * 边界：不读取运行时、不执行搜索/筛选/选择，不在 paint 中创建节点或重建树。
 * 失败语义：非正尺寸在构造期拒绝；搜索身份变化时 updateContent 拒绝并要求宿主重建整棵树。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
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
  private static final int SELECTION_TOP = FILTER_TOP + FILTER_HEIGHT + 4;
  private static final int SELECTION_HEIGHT = 24;
  private static final int SELECTION_GAP = 4;
  private static final int CLEAR_HEIGHT = 20;
  private static final int COLUMN_HEIGHT = 18;
  private static final int ROW_STRIDE = 44;
  private static final int ROW_HEIGHT = 40;
  private static final int SCROLLBAR_GUTTER = 8;
  private static final int CONTROL_GAP = 4;
  private static final int MAX_FILTERS = 3;
  private static final int SCROLL_ROWS_PER_NOTCH = 3;
  private static final String TITLE_FONT = "insignia15LTaa";
  private static final String BODY_FONT = "default";
  // 行内状态签曾用 default（逻辑 15px、视觉行盒 18px）直接塞进 20px 装甲板；
  // 上下环带占用后只剩约 14px 面层，文字必然压住框线。改用共享可读小字号并给足 26px 高度。
  private static final String STATUS_FONT = "default11";
  private static final int STATUS_HEIGHT = UiPillV1.DEFAULT_HEIGHT;
  private static final int STATUS_TOP_INSET = 4;

  private final int width;
  private final int height;
  private final TradingTextFieldV1 searchField;
  private final List<Button> filterButtons;
  private final Button clearButton;
  private final List<Button> rowButtons;
  private final UiSlidingSelectionV1 filterSelectionHighlight = new UiSlidingSelectionV1();
  private final int rowPoolSize;
  private CompanyRailContentV1 content;
  private UiRect titleBounds = UiRect.EMPTY;
  private UiRect countBounds = UiRect.EMPTY;
  private UiRect nameHeaderBounds = UiRect.EMPTY;
  private UiRect statusHeaderBounds = UiRect.EMPTY;
  private UiRect emptyMessageBounds = UiRect.EMPTY;
  private UiRect rowsAreaBounds = UiRect.EMPTY;
  private UiRect[] selectionBounds = new UiRect[0];
  private String hoveredRowId = "";
  private final UiScrollbarV1 scrollbar = new UiScrollbarV1();
  private int pendingFilterFromIndex = -1;
  private long pendingFilterStartNanos = Long.MIN_VALUE;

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
    rowPoolSize = Math.max(1, rowCapacity(height, false, 0, true));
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
      rowButton.setSelectionFillSuppressed(true);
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
    // 搜索框在每次文本变化时就已经刷新结果，回车提交也只重复同一查询；不再并排绘制
    // 一个重复的“查找”按钮，把整行宽度留给占位符和真实查询文本。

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
      button.setSelectionFillSuppressed(true);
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
    configureControls();
  }

  /** 共享可见行预算；含筛选摘要和清除行时统一扣减，宿主切片与视图布局共用同一公式。 */
  public static int rowCapacity(int height, boolean clearActionVisible) {
    return rowCapacity(height, clearActionVisible, 0);
  }

  /** 共享可见行预算；摘要条不可点击，但会占用列表上方的真实布局高度。 */
  public static int rowCapacity(int height, boolean clearActionVisible, int selectionCount) {
    return rowCapacity(height, clearActionVisible, selectionCount, true);
  }

  /** 共享行预算；目标公司列表隐藏通用列头时把这 18px 返还给可见公司行。 */
  public static int rowCapacity(
      int height, boolean clearActionVisible, int selectionCount, boolean headersVisible) {
    int safeSelections = Math.max(0, selectionCount);
    int headerTop =
        SELECTION_TOP
            + safeSelections * (SELECTION_HEIGHT + SELECTION_GAP)
            + (clearActionVisible ? CLEAR_HEIGHT + CONTROL_GAP : 0);
    int rowsTop = headerTop + (headersVisible ? COLUMN_HEIGHT + CONTROL_GAP : CONTROL_GAP);
    return Math.max(1, (height - rowsTop - 6) / ROW_STRIDE);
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
    for (int index = 0; index < content.filters().size(); index++) {
      targets.add(filterButtons.get(index));
    }
    if (content.clearAction() != null) {
      targets.add(clearButton);
    }
    int visibleRows =
        Math.min(
            content.rows().size(),
            Math.min(
                rowButtons.size(),
                rowCapacity(
                    height,
                    content.clearAction() != null,
                    content.selections().size(),
                    headersVisible(content))));
    for (int index = 0; index < visibleRows; index++) {
      targets.add(rowButtons.get(index));
    }
    return Collections.unmodifiableList(targets);
  }

  /**
   * 原地替换动态行、筛选标签、摘要、清除行和滚动状态；不替换搜索框，也不重置输入焦点。
   *
   * @return 搜索规格身份不一致时返回 false，要求宿主重建整棵树
   */
  public boolean updateContent(CompanyRailContentV1 next) {
    CompanyRailContentV1 checked = Objects.requireNonNull(next, "next");
    if (!content.search().id().equals(checked.search().id())) {
      return false;
    }
    int previousSelected = selectedFilterIndex(content);
    int nextSelected = selectedFilterIndex(checked);
    if (previousSelected != nextSelected) {
      pendingFilterFromIndex = previousSelected >= 0 && nextSelected >= 0 ? previousSelected : -1;
      pendingFilterStartNanos = pendingFilterFromIndex >= 0 ? System.nanoTime() : Long.MIN_VALUE;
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

    int countTextWidth =
        content.countText().isEmpty()
            ? 0
            : Math.round(context.textWidth(content.countText(), BODY_FONT));
    int countWidth = countTextWidth == 0 ? 0 : Math.min(84, Math.max(28, countTextWidth + 4));
    int countLeft = Math.max(originX + SIDE_PADDING, contentRight - countWidth);
    if (countWidth > 0) {
      countBounds = UiRect.of(countLeft, originY + HEADER_TOP, countWidth, HEADER_HEIGHT);
    }
    int titleRight = countWidth > 0 ? countLeft - 6 : contentRight;
    titleBounds =
        UiRect.of(
            originX + SIDE_PADDING,
            originY + HEADER_TOP,
            Math.max(1, titleRight - originX - SIDE_PADDING),
            HEADER_HEIGHT);

    int available = Math.max(1, viewWidth - SIDE_PADDING * 2);
    UiLayoutPass.layoutChild(
        searchField,
        UiRect.of(originX + SIDE_PADDING, originY + SEARCH_TOP, available, SEARCH_HEIGHT),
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

    int selectionCount = content.selections().size();
    selectionBounds = new UiRect[selectionCount];
    for (int index = 0; index < selectionCount; index++) {
      int y = originY + SELECTION_TOP + index * (SELECTION_HEIGHT + SELECTION_GAP);
      selectionBounds[index] = UiRect.of(originX + SIDE_PADDING, y, available, SELECTION_HEIGHT);
    }

    boolean clearVisible = content.clearAction() != null;
    int clearTop = originY + SELECTION_TOP + selectionCount * (SELECTION_HEIGHT + SELECTION_GAP);
    if (clearVisible) {
      int clearWidth = Math.min(88, Math.max(48, Math.round(viewWidth * 0.32f)));
      UiLayoutPass.layoutChild(
          clearButton,
          UiRect.of(originX + SIDE_PADDING, clearTop, clearWidth, CLEAR_HEIGHT),
          context);
    } else {
      UiLayoutPass.layoutChild(clearButton, UiRect.EMPTY, context);
    }

    boolean headersVisible = headersVisible(content);
    int headerTop = clearTop - originY + (clearVisible ? CLEAR_HEIGHT + CONTROL_GAP : 0);
    int statusWidth =
        Math.min(82, Math.max(52, Math.round((viewWidth - SIDE_PADDING * 2) * 0.27f)));
    int statusLeft = contentRight - statusWidth;
    int nameLeft = originX + SIDE_PADDING;
    int nameWidth = Math.max(1, statusLeft - 6 - nameLeft);
    nameHeaderBounds =
        headersVisible
            ? UiRect.of(nameLeft, originY + headerTop, nameWidth, COLUMN_HEIGHT)
            : UiRect.EMPTY;
    statusHeaderBounds =
        headersVisible
            ? UiRect.of(statusLeft, originY + headerTop, statusWidth, COLUMN_HEIGHT)
            : UiRect.EMPTY;

    int rowsTop =
        originY + headerTop + (headersVisible ? COLUMN_HEIGHT + CONTROL_GAP : CONTROL_GAP);
    int capacity =
        Math.min(
            content.rows().size(),
            Math.min(
                rowButtons.size(),
                rowCapacity(viewHeight, clearVisible, selectionCount, headersVisible)));
    int rowsBottom = rowsTop + capacity * ROW_STRIDE;
    rowsAreaBounds =
        UiRect.of(originX + SIDE_PADDING, rowsTop, available, Math.max(0, rowsBottom - rowsTop));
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
          UiRect.of(originX + SIDE_PADDING, rowsTop + index * ROW_STRIDE, available, ROW_HEIGHT),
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
    RailScrollV1 scroll = content.scroll();
    UiRect track = scrollbarTrackBounds();
    UiRect hit = scrollbarHitBounds(track);
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      boolean wasHovered = scrollbar.hovered();
      boolean wasDragging = scrollbar.dragging();
      boolean scrollbarActive =
          scroll != null
              && scrollbar.handlePointerMove(
                  hit,
                  track,
                  scroll.visibleFraction(),
                  scroll.scrollFraction(),
                  event.x(),
                  event.y(),
                  this::scrollRailToFraction);
      if (scrollbarActive) {
        setHoveredRowId("");
        if (wasDragging || scrollbar.dragging() || wasHovered != scrollbar.hovered()) {
          invalidate(bounds());
        }
        return true;
      }
      setHoveredRowId(rowIdAt(event.x(), event.y()));
      return false;
    }
    if (scroll == null) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN
        && scrollbar.handlePointerDown(
            hit,
            track,
            scroll.visibleFraction(),
            scroll.scrollFraction(),
            event.x(),
            event.y(),
            this::scrollRailToFraction)) {
      setHoveredRowId("");
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP
        && scrollbar.handlePointerUp(hit, event.x(), event.y())) {
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.WHEEL && bounds().contains(event.x(), event.y())) {
      int rows = UiScrollbarV1.wheelRows(event.wheelDelta(), SCROLL_ROWS_PER_NOTCH);
      scrollRailByRows(scroll, rows);
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.KEY_DOWN) {
      if (event.keyCode() == UiInputEventV1.KEY_UP) {
        scrollRailByRows(scroll, -1);
        return true;
      }
      if (event.keyCode() == UiInputEventV1.KEY_DOWN) {
        scrollRailByRows(scroll, 1);
        return true;
      }
    }
    return false;
  }

  @Override
  public UiNode hitTest(float pointX, float pointY) {
    if (!bounds().contains(pointX, pointY)) {
      return null;
    }
    UiRect track = scrollbarTrackBounds();
    if (track.isPositive() && scrollbarHitBounds(track).contains(pointX, pointY)) {
      // 滚动槽命中优先级高于行按钮；正文保持完整宽度，不为点击余量挤压公司名和状态列。
      return this;
    }
    return super.hitTest(pointX, pointY);
  }

  /**
   * 返回可见公司行底部之后的剩余观察窗；无行或剩余空间不足时为空矩形。
   *
   * <p>真实筛选结果变多时行区自然下探，舷窗只占用已测量行区之后的剩余安全区域并随可用空间收缩；空间低于共享最小尺寸时返回空矩形，
   * 避免留下压扁的窄窗。这里不设固定高度上限，防止行数很少时舷窗下方再次出现整块无意义留白。
   */
  public UiRect portholeBounds() {
    if (!bounds().isPositive() || !rowsAreaBounds.isPositive() || content.rows().isEmpty()) {
      // 尚未布局、筛选结果为空或行区没有真实高度时不能伪造开口，否则宿主会挖空一个无法与内容对应的区域。
      return UiRect.EMPTY;
    }
    TradingWorkstationLayoutV1.Bounds remaining =
        TradingWorkstationPortholeV1.remainingBelow(
            bounds().x(),
            bounds().y(),
            bounds().width(),
            bounds().height(),
            rowsAreaBounds.bottom());
    // 共享几何已经完成安全边距、最小值判断和失败返回；这里只把通用 Bounds 转成页面局部矩形给宿主壳层开孔。
    return remaining == null
        ? UiRect.EMPTY
        : UiRect.of(remaining.x(), remaining.y(), remaining.width(), remaining.height());
  }

  @Override
  protected void onPointerExit() {
    boolean rowHovered = !hoveredRowId.isEmpty();
    boolean scrollbarActive = scrollbar.hovered() || scrollbar.dragging();
    if (!rowHovered && !scrollbarActive) {
      return;
    }
    setHoveredRowId("");
    scrollbar.reset();
    if (scrollbarActive) {
      invalidate(bounds());
    }
  }

  @Override
  protected void onPointerCaptureCancelled() {
    if (scrollbar.dragging()) {
      scrollbar.cancelDrag();
      invalidate(bounds());
    }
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
      paintFilterSelectionHighlight(context);
      paintStructure(context);
      paintSelectionStrips(context);
      paintHeaders(context);
      paintRows(context);
      super.paint(context);
      paintScrollbar(context);
    } finally {
      context.popClip();
    }
  }

  private void configureControls() {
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
    hoveredRowId = "";
  }

  private void paintFilterSelectionHighlight(UiRenderContext context) {
    Button selected = selectedFilterButton();
    if (selected == null) {
      filterSelectionHighlight.reset();
      pendingFilterFromIndex = -1;
      pendingFilterStartNanos = Long.MIN_VALUE;
      return;
    }
    float radius = Math.max(1f, UiRoundedGlassPaintV1.controlRadius(context));
    int fill = context.theme().colors().focus();
    UiRect target = groupedSurface(selected.bounds());
    boolean animating;
    if (pendingFilterFromIndex >= 0
        && pendingFilterFromIndex < filterButtons.size()
        && filterButtons.get(pendingFilterFromIndex) != selected) {
      UiRect from = groupedSurface(filterButtons.get(pendingFilterFromIndex).bounds());
      animating =
          filterSelectionHighlight.paintTransition(
              context, selected, from, target, pendingFilterStartNanos, radius, fill, 0.97f);
      if (!animating) {
        pendingFilterFromIndex = -1;
        pendingFilterStartNanos = Long.MIN_VALUE;
      }
    } else {
      pendingFilterFromIndex = -1;
      pendingFilterStartNanos = Long.MIN_VALUE;
      animating = filterSelectionHighlight.paint(context, selected, target, radius, fill, 0.97f);
    }
    if (animating) {
      invalidate(bounds());
    }
  }

  private Button selectedFilterButton() {
    for (Button button : filterButtons) {
      if (button.isSelected() && button.isEnabled() && button.bounds().isPositive()) {
        return button;
      }
    }
    return null;
  }

  private static int selectedFilterIndex(CompanyRailContentV1 rail) {
    for (int index = 0; index < rail.filters().size(); index++) {
      CompanyRailContentV1.ActionV1 action = rail.filters().get(index);
      if (action.selected() && action.enabled()) {
        return index;
      }
    }
    return -1;
  }

  private static boolean headersVisible(CompanyRailContentV1 rail) {
    return !rail.nameHeader().isEmpty() || !rail.statusHeader().isEmpty();
  }

  private static UiRect groupedSurface(UiRect bounds) {
    return UiRect.of(
        bounds.x() + 2f,
        bounds.y() + 2f,
        Math.max(1f, bounds.width() - 4f),
        Math.max(1f, bounds.height() - 4f));
  }

  private void clearBounds() {
    titleBounds = UiRect.EMPTY;
    countBounds = UiRect.EMPTY;
    nameHeaderBounds = UiRect.EMPTY;
    statusHeaderBounds = UiRect.EMPTY;
    emptyMessageBounds = UiRect.EMPTY;
    rowsAreaBounds = UiRect.EMPTY;
    selectionBounds = new UiRect[0];
  }

  private void paintStructure(UiRenderContext context) {
    if (!headersVisible(content)) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    UiRect area = bounds();
    int selectionCount = content.selections().size();
    int headerTop =
        SELECTION_TOP
            + selectionCount * (SELECTION_HEIGHT + SELECTION_GAP)
            + (content.clearAction() != null ? CLEAR_HEIGHT + CONTROL_GAP : 0);
    float ruleY = area.y() + headerTop + COLUMN_HEIGHT + 1f;
    context.fill(
        UiRect.of(area.x() + 8f, ruleY, Math.max(1f, area.width() - 16f), 1f),
        colors.border(),
        0.30f);
  }

  private void paintSelectionStrips(UiRenderContext context) {
    if (selectionBounds.length == 0) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    for (int index = 0; index < selectionBounds.length; index++) {
      UiRect strip = selectionBounds[index];
      if (!strip.isPositive() || index >= content.selections().size()) {
        continue;
      }
      CompanyRailContentV1.SelectionV1 selection = content.selections().get(index);
      int stripSurface =
          TradingWorkstationPaletteV1.mixRgb(colors.surface(), selection.tone().argb(), 0.08f);
      // 筛选摘要条与列表行共用静态装甲板而非按钮面：固定面层、冷青外沿与银蓝倒角，
      // 语义色只以低比例混入外圈，既保留可辨认的组件边界，也不让筛选状态染色大面积正文。
      UiRoundedGlassPaintV1.fillPanel(
          context, strip, stripSurface, 1f, 5f, selection.tone().argb(), 0.24f);
      float labelWidth =
          Math.min(
              strip.width() * 0.44f,
              Math.max(28f, context.textWidth(selection.label(), BODY_FONT) + 8f));
      UiRect labelRect =
          UiRect.of(strip.x() + 8f, strip.y(), Math.max(1f, labelWidth), strip.height());
      UiRect valueRect =
          UiRect.of(
              labelRect.right() + 4f,
              strip.y(),
              Math.max(1f, strip.right() - labelRect.right() - 8f),
              strip.height());
      drawText(
          context,
          selection.label(),
          labelRect,
          BODY_FONT,
          colors.mutedText(),
          UiTextAlignment.LEFT);
      drawText(
          context,
          selection.value(),
          valueRect,
          TITLE_FONT,
          selection.tone().argb(),
          UiTextAlignment.RIGHT);
    }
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
              rowButton.bounds().x() + 1f,
              rowButton.bounds().y() + 1f,
              Math.max(1f, rowButton.bounds().width() - 4f),
              ROW_HEIGHT - 2f);
      boolean hovered = row.id().equals(hoveredRowId);
      int rowSurface =
          row.selected()
              ? TradingWorkstationPaletteV1.mixRgb(colors.surface(), colors.focus(), 0.055f)
              : hovered
                  ? colors.surface()
                  : TradingWorkstationPaletteV1.mixRgb(
                      colors.surface(),
                      colors.surfaceAlternate(),
                      (index & 1) == 0 ? 0.66f : 0.48f);
      // 行卡片无论是否选中都是独立组件：统一三层实体边，选中/悬停只改变外圈混色，
      // 普通行回到结构边色阶。调用方仍在 rowSurface 上计算名称与副标题对比度。
      UiRoundedGlassPaintV1.fillPanel(
          context,
          rowRect,
          rowSurface,
          1f,
          7f,
          row.selected() || hovered ? colors.focus() : colors.border(),
          row.selected() ? 0.62f : hovered ? 0.26f : 0.04f);
      int statusWidth =
          Math.min(
              78, Math.max(46, Math.round(context.textWidth(row.statusText(), STATUS_FONT) + 14f)));
      int statusLeft = Math.round(rowRect.right() - 8f - statusWidth);
      UiRect statusRect =
          UiRect.of(statusLeft, rowRect.y() + STATUS_TOP_INSET, statusWidth, STATUS_HEIGHT);
      int rawStatusTone = row.statusTone().argb();
      int statusSurface = TradingWorkstationPaletteV1.mixRgb(rowSurface, rawStatusTone, 0.16f);
      // 状态签先把 16% 语义色预合成到当前行面层，再用同一个不透明结果绘制面层和文字；
      // 这消除旧代码“绘制按 16%、文字按 13%”的底色偏差，也避免状态签在悬停行上发脏。
      UiRoundedGlassPaintV1.fillPanel(
          context, statusRect, statusSurface, 1f, 7f, rawStatusTone, 0.42f);
      int nameLeft = Math.round(rowRect.x() + 9f);
      int nameWidth = Math.max(1, statusLeft - 7 - nameLeft);
      int preferredName =
          row.nameColorArgb() != 0
              ? row.nameColorArgb()
              : row.selected() ? colors.focus() : colors.text();
      int nameColor = colors.ensureContrast(preferredName, rowSurface, 7.0d);
      boolean hasSubtitle = !row.subtitle().isEmpty();
      drawText(
          context,
          row.name(),
          UiRect.of(nameLeft, rowRect.y() + (hasSubtitle ? 3f : 9f), nameWidth, 18f),
          TITLE_FONT,
          nameColor,
          UiTextAlignment.LEFT);
      if (hasSubtitle) {
        // 副标题使用真实 default 字形带，16px 槽位才能完整容纳 14–15px 的视觉行高；
        // 旧 14px 槽位会把字母下伸部和部分中文字形底边裁掉，多行证据场景会直接失败。
        drawText(
            context,
            row.subtitle(),
            UiRect.of(nameLeft, rowRect.y() + 21f, nameWidth, 16f),
            BODY_FONT,
            colors.readableText(colors.mutedText(), rowSurface),
            UiTextAlignment.LEFT);
      }
      drawText(
          context,
          row.statusText(),
          statusRect,
          STATUS_FONT,
          colors.readableText(rawStatusTone, statusSurface),
          UiTextAlignment.CENTER);
    }
  }

  private void paintScrollbar(UiRenderContext context) {
    RailScrollV1 scroll = content.scroll();
    UiRect track = scrollbarTrackBounds();
    if (scroll == null || !scroll.scrollable() || !track.isPositive()) {
      return;
    }
    scrollbar.paint(context, track, scroll.visibleFraction(), scroll.scrollFraction());
    if (scroll.firstVisibleRow() > 0) {
      context.fill(
          UiRect.of(rowsAreaBounds.x(), rowsAreaBounds.y(), rowsAreaBounds.width(), 1f),
          context.theme().colors().focus(),
          0.20f);
    }
    if (scroll.firstVisibleRow() + scroll.visibleRowCount() < scroll.totalRowCount()) {
      context.fill(
          UiRect.of(
              rowsAreaBounds.x(),
              Math.max(rowsAreaBounds.y(), rowsAreaBounds.bottom() - 1f),
              rowsAreaBounds.width(),
              1f),
          context.theme().colors().focus(),
          0.20f);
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
    String fitted = UiSingleLineTextFitV1.fit(context, text, font, bounds.width());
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

  private String rowIdAt(float x, float y) {
    if (!rowsAreaBounds.isPositive() || !rowsAreaBounds.contains(x, y)) {
      return "";
    }
    for (int index = 0; index < rowButtons.size(); index++) {
      UiRect rowBounds = rowButtons.get(index).bounds();
      if (rowBounds.isPositive()
          && x >= rowBounds.x()
          && x < rowBounds.right()
          && y >= rowBounds.y()
          && y < rowBounds.bottom()) {
        return index < content.rows().size() ? content.rows().get(index).id() : "";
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

  private UiRect scrollbarTrackBounds() {
    RailScrollV1 scroll = content.scroll();
    if (scroll == null || !scroll.scrollable() || !rowsAreaBounds.isPositive()) {
      return UiRect.EMPTY;
    }
    return UiRect.of(
        bounds().right() - UiScrollbarV1.TRACK_WIDTH - 2f,
        rowsAreaBounds.y() + 1f,
        UiScrollbarV1.TRACK_WIDTH,
        Math.max(1f, rowsAreaBounds.height() - 2f));
  }

  private UiRect scrollbarHitBounds(UiRect track) {
    if (track == null || !track.isPositive()) {
      return UiRect.EMPTY;
    }
    return UiRect.of(
        bounds().right() - SCROLLBAR_GUTTER, track.y(), SCROLLBAR_GUTTER, track.height());
  }

  private void scrollRailToFraction(float fraction) {
    RailScrollV1 scroll = content.scroll();
    if (scroll == null || !scroll.scrollable()) {
      return;
    }
    float clamped = Math.max(0f, Math.min(1f, fraction));
    int maximum = scroll.totalRowCount() - scroll.visibleRowCount();
    int target = Math.round(clamped * maximum);
    scroll.scrollByRows(target - scroll.firstVisibleRow());
  }

  /** 内容窗口真实移动后清除旧行悬停；已经位于顶部/底部边界的重复按键不会误清当前悬停。 */
  private void scrollRailByRows(RailScrollV1 scroll, int deltaRows) {
    if (scroll == null || deltaRows == 0 || !scroll.scrollable()) {
      return;
    }
    boolean canMove =
        deltaRows < 0
            ? scroll.firstVisibleRow() > 0
            : scroll.firstVisibleRow() + scroll.visibleRowCount() < scroll.totalRowCount();
    scroll.scrollByRows(deltaRows);
    if (canMove) {
      setHoveredRowId("");
    }
  }

  @Override
  boolean hasTransientAnimation(long nowNanos) {
    return filterSelectionHighlight.hasTransientAnimation(nowNanos)
        || super.hasTransientAnimation(nowNanos);
  }
}
