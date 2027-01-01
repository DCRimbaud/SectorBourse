/*
 * 职责：把 MarketRailContentV1 组合为页签、控制按钮、列头、固定行槽、自选符号和滚动条。
 * 输入/输出：固定宽高与不可变内容输出单一 UiRoot 子树、稳定焦点顺序和局部原地更新。
 * 不变量：行槽与自选槽数量固定；行内容变化只重配现有控件；名称/价格/附加信息/涨跌列不重叠。
 * 边界：不读取运行时、不排序/筛选、不执行交易；滚轮只请求调用方更新可见窗口。
 * 失败语义：非正尺寸在构造期拒绝；页签/控制结构变化时 updateContent 拒绝并要求宿主重建。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 运行时和 Java2D 预览共同消费的左侧自选/股票轨道。 */
public final class MarketRailViewV1 extends UiContainer {
  private static final int SIDE_PADDING = 10;
  private static final int HEADER_TOP = 6;
  private static final int HEADER_HEIGHT = 20;
  private static final int TABS_TOP = 28;
  private static final int TABS_HEIGHT = 24;
  private static final int CONTROLS_TOP = 54;
  private static final int CONTROLS_HEIGHT = 22;
  private static final int COLUMN_HEIGHT = 18;
  private static final int COLUMN_BOTTOM_GAP = 6;
  private static final int ROW_HEIGHT = 44;
  private static final int TOP_LINE_TOP = 3;
  private static final int TOP_LINE_HEIGHT = 20;
  private static final int BOTTOM_LINE_TOP = 23;
  private static final int BOTTOM_LINE_HEIGHT = 18;
  private static final int ROW_LEFT = 28;
  private static final int TOGGLE_LEFT = 4;
  private static final int TOGGLE_WIDTH = 20;
  private static final int SCROLLBAR_GUTTER = 8;
  private static final int CONTROL_GAP = 4;

  /** 单个工具按钮的测量上限；必须容纳英文 “Since start >” 而不触发裁字。 */
  private static final int MAX_CONTROL_PREFERRED_WIDTH = 124;

  private static final int SCROLL_ROWS_PER_NOTCH = 2;
  private static final String TITLE_FONT = "insignia15LTaa";
  private static final String BODY_FONT = "default";
  private static final String VALUE_FONT = "insignia12bold";
  private static final String NAME_FONT = "insignia12bold";
  private static final String ASSET_TAG_FONT = "arial12bold";
  private static final String COMPACT_META_FONT = "arial10";
  private static final String SMALL_META_FONT = "small_fonts8";
  private static final int ASSET_TAG_PADDING = 2;
  private static final int ASSET_TAG_GAP = 2;
  private static final int ASSET_TAG_HEIGHT = 17;

  private final int width;
  private final int height;
  private final List<Button> tabButtons;
  private final List<Button> controlButtons;
  private final List<Button> rowButtons;
  private final List<GlyphButton> toggleButtons;
  private final List<UiNode> focusTargets;
  private final UiSlidingSelectionV1 tabSelectionHighlight = new UiSlidingSelectionV1();
  private int pendingTabFromIndex = -1;
  private long pendingTabStartNanos = Long.MIN_VALUE;
  private final Map<String, UiRect> nameBounds = new LinkedHashMap<String, UiRect>();
  private final Map<String, UiRect> priceBounds = new LinkedHashMap<String, UiRect>();
  private final Map<String, UiRect> metaBounds = new LinkedHashMap<String, UiRect>();
  private final Map<String, UiRect> changeBounds = new LinkedHashMap<String, UiRect>();
  private final Map<String, UiRect> assetTagBounds = new LinkedHashMap<String, UiRect>();
  private final Map<String, String> displayMeta = new LinkedHashMap<String, String>();
  private int layoutRowLeft = ROW_LEFT;
  private int layoutSidePadding = SIDE_PADDING;
  private int layoutToggleLeft = TOGGLE_LEFT;
  private int layoutToggleWidth = TOGGLE_WIDTH;
  private int layoutValueLeft = 0;
  private int layoutValueWidth = 0;
  private int layoutLeftWidth = 0;
  private int layoutRowGap = 6;
  private String layoutMetaFont = BODY_FONT;
  private String layoutHeaderFont = BODY_FONT;
  private String headerRightText = "";
  private MarketRailContentV1 content;
  private UiRect titleBounds = UiRect.EMPTY;
  private UiRect countBounds = UiRect.EMPTY;
  private UiRect nameHeaderBounds = UiRect.EMPTY;
  private UiRect priceHeaderBounds = UiRect.EMPTY;
  private UiRect columnHeaderBounds = UiRect.EMPTY;
  private UiRect emptyMessageBounds = UiRect.EMPTY;
  private UiRect emptyStateBounds = UiRect.EMPTY;
  private UiRect rowsAreaBounds = UiRect.EMPTY;
  private String hoveredRowId = "";
  private final UiScrollbarV1 scrollbar = new UiScrollbarV1();

  public MarketRailViewV1(int width, int height, MarketRailContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("market rail requires positive width and height");
    }
    this.width = width;
    this.height = height;
    this.content = Objects.requireNonNull(content, "content");
    UiProductionDataChainV1.bindField(this, "market.watchlist.rows");
    UiProductionDataChainV1.bindField(this, "market.watchlist.total_count");
    UiProductionDataChainV1.bindField(this, "market.watchlist.visible_count");
    UiProductionDataChainV1.bindField(this, "market.rail.view");
    List<Button> createdTabs = new ArrayList<Button>();
    for (MarketRailContentV1.ActionV1 tab : content.tabs()) {
      Button button = createActionButton(tab, TABS_HEIGHT, true);
      UiProductionDataChainV1.bindControl(button, tab.id());
      createdTabs.add(button);
      addChild(button);
    }
    tabButtons = Collections.unmodifiableList(createdTabs);
    List<Button> createdControls = new ArrayList<Button>();
    for (MarketRailContentV1.ActionV1 control : content.controls()) {
      Button button = createActionButton(control, CONTROLS_HEIGHT, false);
      UiProductionDataChainV1.bindControl(button, control.id());
      createdControls.add(button);
      addChild(button);
    }
    controlButtons = Collections.unmodifiableList(createdControls);

    int rowPoolSize = Math.max(1, rowCapacity(height, !content.controls().isEmpty()));
    List<Button> createdRows = new ArrayList<Button>(rowPoolSize);
    List<GlyphButton> createdToggles = new ArrayList<GlyphButton>(rowPoolSize);
    for (int index = 0; index < rowPoolSize; index++) {
      final int slot = index;
      Button rowButton =
          new Button(
              UiStyle.of(),
              "",
              UiTextStyle.singleLine(BODY_FONT, 12).ellipsize(false),
              UiTheme.defaults().colors().text(),
              ignored -> {
                MarketRailContentV1.RowV1 row = rowAt(slot);
                if (row == null) {
                  return false;
                }
                row.selectActivation().run();
                return true;
              },
              false);
      rowButton.setEnabled(false);
      UiProductionDataChainV1.bindControl(rowButton, "@market-row-select");
      createdRows.add(rowButton);
      addChild(rowButton);
      GlyphButton toggle =
          new GlyphButton(
              "market-row-toggle-" + index,
              TOGGLE_WIDTH,
              ROW_HEIGHT,
              GlyphButton.Kind.PLUS,
              UiTheme.defaults().colors().mutedText(),
              1f,
              1.8f,
              () -> {
                MarketRailContentV1.RowV1 row = rowAt(slot);
                if (row != null) {
                  row.toggleWatchlistActivation().run();
                }
              });
      toggle.setEnabled(false);
      UiProductionDataChainV1.bindControl(toggle, "@market-row-watchlist");
      createdToggles.add(toggle);
      addChild(toggle);
    }
    rowButtons = Collections.unmodifiableList(createdRows);
    toggleButtons = Collections.unmodifiableList(createdToggles);
    List<UiNode> targets = new ArrayList<UiNode>();
    targets.addAll(tabButtons);
    targets.addAll(controlButtons);
    for (int index = 0; index < rowButtons.size(); index++) {
      targets.add(rowButtons.get(index));
      targets.add(toggleButtons.get(index));
    }
    focusTargets = Collections.unmodifiableList(targets);
    configureRows();
  }

  /** 返回当前轨道可见行预算；运行时分页/滚动请求与组件布局共用同一公式。 */
  public static int rowCapacity(int height, boolean controlsVisible) {
    int headerTop = controlsVisible ? CONTROLS_TOP + 26 : TABS_TOP + 26;
    int rowsTop = headerTop + COLUMN_HEIGHT + COLUMN_BOTTOM_GAP;
    return Math.max(1, (height - rowsTop - 6) / ROW_HEIGHT);
  }

  public Button tabButton(String id) {
    for (int index = 0; index < tabButtons.size(); index++) {
      MarketRailContentV1.ActionV1 action = content.tabs().get(index);
      if (action.id().equals(id)) {
        return tabButtons.get(index);
      }
    }
    throw new IllegalArgumentException("unknown market rail tab: " + id);
  }

  /** 轨道重建时延续上一个页签的滑动起点。 */
  public void setTabSelectionSlide(int previousIndex, long startNanos) {
    pendingTabFromIndex =
        previousIndex >= 0 && previousIndex < tabButtons.size() ? previousIndex : -1;
    pendingTabStartNanos = startNanos;
    invalidate(bounds());
  }

  public Button controlButton(String id) {
    for (int index = 0; index < controlButtons.size(); index++) {
      MarketRailContentV1.ActionV1 action = content.controls().get(index);
      if (action.id().equals(id)) {
        return controlButtons.get(index);
      }
    }
    throw new IllegalArgumentException("unknown market rail control: " + id);
  }

  public Button rowButton(String id) {
    int index = requireRowIndex(id);
    if (index >= rowButtons.size()) {
      throw new IllegalArgumentException("unknown market rail row: " + id);
    }
    return rowButtons.get(index);
  }

  public GlyphButton toggleButton(String id) {
    int index = requireRowIndex(id);
    if (index >= toggleButtons.size()) {
      throw new IllegalArgumentException("unknown market rail row: " + id);
    }
    return toggleButtons.get(index);
  }

  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  public UiRect nameBounds(String id) {
    return boundsFrom(nameBounds, id, "row");
  }

  public UiRect priceBounds(String id) {
    return boundsFrom(priceBounds, id, "row");
  }

  public UiRect metaBounds(String id) {
    return boundsFrom(metaBounds, id, "row");
  }

  public UiRect changeBounds(String id) {
    return boundsFrom(changeBounds, id, "row");
  }

  /**
   * 在不改变页签/控制结构时原地更新可见行、价格、选中态与自选符号。
   *
   * <p>滚动时只替换当前窗口的行内容，固定行槽和符号槽实例保持不变，避免滚轮触发整棵树重建。
   *
   * @return 结构变化需要宿主重建时返回 false
   */
  public boolean updateContent(MarketRailContentV1 next) {
    MarketRailContentV1 checked = Objects.requireNonNull(next, "next");
    if (!sameActions(content.tabs(), checked.tabs())
        || !sameActions(content.controls(), checked.controls())) {
      return false;
    }
    content = checked;
    configureRows();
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
    titleBounds = UiRect.EMPTY;
    countBounds = UiRect.EMPTY;
    nameHeaderBounds = UiRect.EMPTY;
    priceHeaderBounds = UiRect.EMPTY;
    columnHeaderBounds = UiRect.EMPTY;
    emptyMessageBounds = UiRect.EMPTY;
    emptyStateBounds = UiRect.EMPTY;
    rowsAreaBounds = UiRect.EMPTY;
    nameBounds.clear();
    priceBounds.clear();
    metaBounds.clear();
    changeBounds.clear();
    assetTagBounds.clear();
    displayMeta.clear();
    headerRightText = "";
    int contentRight = originX + viewWidth - SIDE_PADDING;
    int headerRight = contentRight;

    int countTextWidth =
        content.countText().isEmpty()
            ? 0
            : Math.round(context.textWidth(content.countText(), BODY_FONT));
    int countWidth = countTextWidth == 0 ? 0 : Math.min(72, Math.max(24, countTextWidth + 4));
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
    layoutTabs(originX, originY, viewWidth, context);
    layoutControls(originX, originY, viewWidth, context);
    boolean controlsVisible = !content.controls().isEmpty();
    int headerTop = controlsVisible ? CONTROLS_TOP + 26 : TABS_TOP + 26;
    boolean compact = viewWidth < 250;
    layoutRowLeft = compact ? 22 : ROW_LEFT;
    layoutSidePadding = compact ? 6 : SIDE_PADDING;
    layoutToggleLeft = compact ? 2 : TOGGLE_LEFT;
    layoutToggleWidth = compact ? 17 : TOGGLE_WIDTH;
    layoutRowGap = compact ? 4 : 6;
    int nameLeft = originX + layoutRowLeft;
    // 正文字段继续使用完整内容宽度；滚动条命中优先级由 hitTest 处理，避免为交互槽位牺牲文字空间。
    int available = Math.max(24, viewWidth - layoutRowLeft - layoutSidePadding);
    int capacity = Math.min(content.rows().size(), rowCapacity(viewHeight, controlsVisible));
    int measuredValue = 44;
    for (int index = 0; index < capacity; index++) {
      MarketRailContentV1.RowV1 row = content.rows().get(index);
      if (!row.priceText().isEmpty()) {
        measuredValue =
            Math.max(
                measuredValue, (int) Math.ceil(context.textWidth(row.priceText(), VALUE_FONT)));
      }
      if (!row.changeText().isEmpty()) {
        measuredValue =
            Math.max(
                measuredValue, (int) Math.ceil(context.textWidth(row.changeText(), VALUE_FONT)));
      }
    }
    int valueCap = Math.max(42, Math.min(86, Math.round(available * 0.44f)));
    layoutValueWidth = Math.max(42, Math.min(valueCap, measuredValue + 2));
    layoutLeftWidth = Math.max(48, available - layoutValueWidth - layoutRowGap);
    layoutValueLeft = originX + viewWidth - layoutSidePadding - layoutValueWidth;
    layoutMetaFont = chooseMetaFont(context, capacity, compact, layoutLeftWidth);
    layoutHeaderFont = compact ? COMPACT_META_FONT : BODY_FONT;
    headerRightText = content.priceHeader();
    if (!content.changeHeader().isEmpty()) {
      String combined = content.priceHeader() + " / " + content.changeHeader();
      if (context.textWidth(combined, layoutHeaderFont) <= layoutValueWidth) {
        headerRightText = combined;
      }
    }
    nameHeaderBounds = UiRect.of(nameLeft, originY + headerTop, layoutLeftWidth, COLUMN_HEIGHT);
    priceHeaderBounds =
        UiRect.of(layoutValueLeft, originY + headerTop, layoutValueWidth, COLUMN_HEIGHT);
    columnHeaderBounds =
        UiRect.of(
            originX + SIDE_PADDING,
            originY + headerTop,
            Math.max(1, viewWidth - SIDE_PADDING * 2),
            COLUMN_HEIGHT);
    int rowsTop = originY + headerTop + COLUMN_HEIGHT + COLUMN_BOTTOM_GAP;
    rowsAreaBounds =
        UiRect.of(
            originX + layoutSidePadding,
            rowsTop,
            Math.max(1, viewWidth - layoutSidePadding * 2),
            Math.max(0, capacity * ROW_HEIGHT));
    for (int index = 0; index < rowButtons.size(); index++) {
      Button rowButton = rowButtons.get(index);
      GlyphButton toggleButton = toggleButtons.get(index);
      if (index >= capacity) {
        rowButton.setEnabled(false);
        toggleButton.setEnabled(false);
        UiLayoutPass.layoutChild(rowButton, UiRect.EMPTY, context);
        UiLayoutPass.layoutChild(toggleButton, UiRect.EMPTY, context);
        continue;
      }
      rowButton.setEnabled(true);
      toggleButton.setEnabled(true);
      MarketRailContentV1.RowV1 row = content.rows().get(index);
      int rowTop = rowsTop + index * ROW_HEIGHT;
      UiLayoutPass.layoutChild(
          rowButton,
          UiRect.of(originX + layoutRowLeft, rowTop, Math.max(1, available), ROW_HEIGHT),
          context);
      UiLayoutPass.layoutChild(
          toggleButton,
          UiRect.of(originX + layoutToggleLeft, rowTop + 1, layoutToggleWidth, ROW_HEIGHT - 2),
          context);
      nameBounds.put(
          row.id(), UiRect.of(nameLeft, rowTop + TOP_LINE_TOP, layoutLeftWidth, TOP_LINE_HEIGHT));
      priceBounds.put(
          row.id(),
          UiRect.of(layoutValueLeft, rowTop + TOP_LINE_TOP, layoutValueWidth, TOP_LINE_HEIGHT));
      changeBounds.put(
          row.id(),
          UiRect.of(
              layoutValueLeft, rowTop + BOTTOM_LINE_TOP, layoutValueWidth, BOTTOM_LINE_HEIGHT));
      String tag = row.assetTag();
      int tagWidth =
          tag.isEmpty()
              ? 0
              : Math.min(
                  layoutLeftWidth,
                  (int) Math.ceil(context.textWidth(tag, ASSET_TAG_FONT)) + ASSET_TAG_PADDING * 2);
      int tagTotal = tag.isEmpty() ? 0 : tagWidth + ASSET_TAG_GAP;
      if (!tag.isEmpty()) {
        assetTagBounds.put(
            row.id(),
            UiRect.of(
                nameLeft,
                rowTop + BOTTOM_LINE_TOP + (BOTTOM_LINE_HEIGHT - ASSET_TAG_HEIGHT) / 2,
                tagWidth,
                ASSET_TAG_HEIGHT));
      }
      int metaWidth = Math.max(1, layoutLeftWidth - tagTotal);
      metaBounds.put(
          row.id(),
          UiRect.of(nameLeft + tagTotal, rowTop + BOTTOM_LINE_TOP, metaWidth, BOTTOM_LINE_HEIGHT));
      String meta = row.metaText();
      String factionOnly = factionPart(meta);
      String shown = context.textWidth(meta, layoutMetaFont) <= metaWidth ? meta : factionOnly;
      displayMeta.put(row.id(), shown);
    }
    if (content.rows().isEmpty()) {
      // 空列表不再把一行提示贴在表头下方；空状态卡片在剩余列表区域内垂直居中，
      // 高度受 96px 上限约束，避免高侧栏出现夸张的大块空白容器。
      int availableEmptyHeight = Math.max(44, viewHeight - (rowsTop - originY) - 10);
      int panelHeight = Math.min(96, availableEmptyHeight);
      int emptyTop = rowsTop + 4 + Math.max(0, (availableEmptyHeight - panelHeight - 8) / 2);
      emptyStateBounds =
          UiRect.of(
              originX + SIDE_PADDING,
              emptyTop,
              Math.max(1, viewWidth - SIDE_PADDING * 2),
              panelHeight);
      emptyMessageBounds =
          UiRect.of(
              emptyStateBounds.x() + 10f,
              emptyStateBounds.y() + (emptyStateBounds.height() - 18f) * 0.5f,
              Math.max(1f, emptyStateBounds.width() - 20f),
              18f);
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
      // 命中槽覆盖轨道左右安全余量，必须早于行按钮判定；否则容器会返回行按钮，
      // 让轨道按下和拖动被错误解释成选择公司。
      return this;
    }
    return super.hitTest(pointX, pointY);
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
      paintTabSurfaces(context);
      paintControlSurfaces(context);
      Button selectedTab = selectedTab();
      if (selectedTab != null) {
        // 页签改为低圆角表格栏目标记，不再使用贯穿整行的胶囊凹槽；
        // 选中滑块仍复用同一动画器，保持切换连续但不破坏表格横向基线。
        float radius = 4f;
        int fill = context.theme().colors().focus();
        UiRect target = railControlSurface(selectedTab.bounds());
        boolean animating;
        if (pendingTabFromIndex >= 0
            && pendingTabFromIndex < tabButtons.size()
            && tabButtons.get(pendingTabFromIndex) != selectedTab) {
          UiRect from = railControlSurface(tabButtons.get(pendingTabFromIndex).bounds());
          animating =
              tabSelectionHighlight.paintTransition(
                  context, selectedTab, from, target, pendingTabStartNanos, radius, fill, 0.97f);
          if (!animating) {
            pendingTabFromIndex = -1;
            pendingTabStartNanos = Long.MIN_VALUE;
          }
        } else {
          pendingTabFromIndex = -1;
          pendingTabStartNanos = Long.MIN_VALUE;
          animating =
              tabSelectionHighlight.paint(context, selectedTab, target, radius, fill, 0.97f);
        }
        if (animating) {
          invalidate(bounds());
        }
      } else {
        tabSelectionHighlight.reset();
        pendingTabFromIndex = -1;
        pendingTabStartNanos = Long.MIN_VALUE;
      }
      paintStructure(context);
      paintHeaders(context);
      paintRows(context);
      super.paint(context);
      paintScrollbar(context);
    } finally {
      context.popClip();
    }
  }

  private void configureRows() {
    for (int index = 0; index < rowButtons.size(); index++) {
      Button rowButton = rowButtons.get(index);
      GlyphButton toggle = toggleButtons.get(index);
      if (index >= content.rows().size()) {
        rowButton.setEnabled(false);
        rowButton.setSelected(false);
        toggle.setEnabled(false);
        continue;
      }
      MarketRailContentV1.RowV1 row = content.rows().get(index);
      rowButton.setSelected(row.selected());
      toggle.setKind(row.watched() ? GlyphButton.Kind.MINUS : GlyphButton.Kind.PLUS);
      toggle.setColorArgb(
          row.watched()
              ? UiTheme.defaults().colors().info()
              : UiTheme.defaults().colors().mutedText());
    }
  }

  private void layoutTabs(int originX, int originY, int viewWidth, UiTextMeasureContext context) {
    if (tabButtons.isEmpty()) {
      return;
    }
    int available = Math.max(1, viewWidth - SIDE_PADDING * 2);
    int gapTotal = CONTROL_GAP * (tabButtons.size() - 1);
    int tabWidth = Math.max(1, (available - gapTotal) / tabButtons.size());
    int x = originX + SIDE_PADDING;
    for (Button button : tabButtons) {
      UiLayoutPass.layoutChild(
          button, UiRect.of(x, originY + TABS_TOP, tabWidth, TABS_HEIGHT), context);
      x += tabWidth + CONTROL_GAP;
    }
  }

  private void layoutControls(
      int originX, int originY, int viewWidth, UiTextMeasureContext context) {
    if (controlButtons.isEmpty()) {
      return;
    }
    int available = Math.max(1, viewWidth - SIDE_PADDING * 2);
    int gapTotal = CONTROL_GAP * (controlButtons.size() - 1);
    int[] preferred = new int[controlButtons.size()];
    int[] minimum = new int[controlButtons.size()];
    int total = gapTotal;
    for (int index = 0; index < controlButtons.size(); index++) {
      // measure 的结果已包含按钮左右 padding；再夹在紧凑下限和可读上限之间，
      // 让“开盘至今 / Since start”等长周期按钮拿到真实文本宽度，同时不挤压三个短排序按钮。
      int measured =
          controlButtons
              .get(index)
              .measure(MeasureSpec.unspecified(), MeasureSpec.exactly(CONTROLS_HEIGHT), context)
              .width();
      preferred[index] = Math.max(34, Math.min(MAX_CONTROL_PREFERRED_WIDTH, measured));
      minimum[index] = Math.min(preferred[index], 34);
      total += preferred[index];
    }
    int[] widths = preferred.clone();
    int overflow = Math.max(0, total - available);
    if (overflow > 0) {
      // 只有整行放不下时才从各按钮相对下限的“可压缩余量”里按比例回收像素，
      // 先保住短按钮的最小可点宽度，再让长周期按钮承担主要收缩，避免一刀切缩放后文字直接消失。
      int totalSlack = 0;
      for (int index = 0; index < widths.length; index++) {
        totalSlack += Math.max(0, preferred[index] - minimum[index]);
      }
      if (totalSlack > 0) {
        int removed = 0;
        for (int index = 0; index < widths.length; index++) {
          int slack = Math.max(0, preferred[index] - minimum[index]);
          int cut =
              overflow >= totalSlack
                  ? slack
                  : (int) Math.floor(overflow * (double) slack / totalSlack);
          widths[index] = preferred[index] - cut;
          removed += cut;
        }
        int remaining = overflow - removed;
        while (remaining > 0) {
          int widest = -1;
          int widestSlack = 0;
          for (int index = 0; index < widths.length; index++) {
            int slack = widths[index] - minimum[index];
            if (slack > widestSlack) {
              widest = index;
              widestSlack = slack;
            }
          }
          if (widest < 0) {
            break;
          }
          widths[widest]--;
          remaining--;
        }
      }
    }
    int x = originX + SIDE_PADDING;
    for (int index = 0; index < controlButtons.size(); index++) {
      int controlWidth = Math.max(1, widths[index]);
      UiLayoutPass.layoutChild(
          controlButtons.get(index),
          UiRect.of(x, originY + CONTROLS_TOP, controlWidth, CONTROLS_HEIGHT),
          context);
      x += controlWidth + CONTROL_GAP;
    }
  }

  private void paintStructure(UiRenderContext context) {
    UiTheme.Colors colors = context.theme().colors();
    UiRect area = bounds();
    int headerTop = content.controls().isEmpty() ? TABS_TOP + 26 : CONTROLS_TOP + 26;
    float ruleY = area.y() + headerTop + COLUMN_HEIGHT + 1f;
    if (!tabButtons.isEmpty()) {
      // 页签栏和工具项各用一条细分隔线收口，形成清楚的表头层级，
      // 避免原先多层圆角凹槽把左栏切成碎片。
      context.fill(
          UiRect.of(area.x() + 8f, area.y() + TABS_TOP + TABS_HEIGHT + 1f, area.width() - 16f, 1f),
          colors.border(),
          0.28f);
    }
    if (!controlButtons.isEmpty()) {
      context.fill(
          UiRect.of(
              area.x() + 8f,
              area.y() + CONTROLS_TOP + CONTROLS_HEIGHT + 1f,
              area.width() - 16f,
              1f),
          colors.border(),
          0.22f);
    }
    if (columnHeaderBounds.isPositive()) {
      int headerSurface =
          TradingWorkstationPaletteV1.mixRgb(colors.surface(), colors.surfaceAlternate(), 0.78f);
      // 列标题是稳定表头组件：先将半透明底色预合成到父面板，再用三层实体边塑形；
      // 下方 1px 规则线继续承担列头与行数据的阅读分隔，不再让表头自身退化成一条细线。
      UiRoundedGlassPaintV1.fillPanel(
          context, columnHeaderBounds, headerSurface, 1f, 4f, colors.border(), 0.10f);
      context.fill(
          UiRect.of(
              columnHeaderBounds.x(),
              columnHeaderBounds.bottom() - 1f,
              columnHeaderBounds.width(),
              1f),
          colors.border(),
          0.28f);
    }
    if (emptyStateBounds.isPositive() && content.rows().isEmpty()) {
      int emptySurface =
          TradingWorkstationPaletteV1.mixRgb(colors.surface(), colors.surfaceAlternate(), 0.58f);
      // 空状态是独立提示组件；面层固定为预合成色，文本对比度与该值一致，
      // 结构边由共享装甲板承担，避免一块半透明平底外面只挂一圈细灰线。
      UiRoundedGlassPaintV1.fillPanel(
          context, emptyStateBounds, emptySurface, 1f, 6f, colors.focus(), 0.22f);
    }
    context.fill(
        UiRect.of(area.x() + 8f, ruleY, Math.max(1f, area.width() - 16f), 1f),
        colors.border(),
        0.30f);
  }

  /** 绘制页签的静态底板；选中动画层在其上覆盖，非选中页签也使用压缩三层实体边。 */
  private void paintTabSurfaces(UiRenderContext context) {
    if (tabButtons.isEmpty()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    for (int index = 0; index < tabButtons.size(); index++) {
      Button button = tabButtons.get(index);
      if (!button.bounds().isPositive()) {
        continue;
      }
      UiRect surface = railControlSurface(button.bounds());
      MarketRailContentV1.ActionV1 action = content.tabs().get(index);
      if (!action.selected()) {
        // 未选页签仍处于下沉轨道内，只把 grooveFill 轻微抬向 surface；Button 对
        // drawChrome=false 的文字底线按 grooveFill 计算，因此不用半透明叠色猜对比度。
        int face =
            TradingWorkstationPaletteV1.mixRgb(
                UiRoundedGlassPaintV1.grooveFill(colors),
                colors.surface(),
                action.enabled() ? 0.18f : 0.06f);
        UiRoundedGlassPaintV1.fillPanel(
            context, surface, face, 1f, 4f, colors.focus(), action.enabled() ? 0.10f : 0.02f);
      }
    }
  }

  /** 工具项以低圆角表格单元呈现；选中项只强调语义色边框与浅底，避免与页签抢层级。 */
  private void paintControlSurfaces(UiRenderContext context) {
    if (controlButtons.isEmpty()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    for (int index = 0; index < controlButtons.size(); index++) {
      Button button = controlButtons.get(index);
      if (!button.bounds().isPositive()) {
        continue;
      }
      UiRect surface = railControlSurface(button.bounds());
      MarketRailContentV1.ActionV1 action = content.controls().get(index);
      int tone = action.tone().argb(colors);
      int face =
          action.selected()
              ? TradingWorkstationPaletteV1.mixRgb(colors.surface(), tone, 0.16f)
              : colors.surface();
      float large =
          UiRoundedGlassPaintV1.armorLargeCut(
              surface, Math.max(3f, Math.min(6f, surface.height() * 0.24f)));
      float small = UiRoundedGlassPaintV1.armorSmallCut(large);
      if (action.selected()) {
        UiRoundedGlassPaintV1.fillArmorControl(
            context,
            surface,
            large,
            small,
            large,
            small,
            face,
            action.enabled() ? 0.98f : 0.72f,
            tone,
            action.enabled() ? 0.60f : 0.28f);
      } else {
        UiRoundedGlassPaintV1.fillArmorControl(
            context,
            surface,
            large,
            small,
            large,
            small,
            face,
            action.enabled() ? 0.94f : 0.66f,
            colors.focus(),
            action.enabled() ? 0.10f : 0f);
      }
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
          colors.text(),
          UiTextAlignment.RIGHT);
    }
    if (nameHeaderBounds.isPositive()) {
      drawText(
          context,
          content.nameHeader(),
          nameHeaderBounds,
          BODY_FONT,
          colors.text(),
          UiTextAlignment.LEFT);
    }
    if (priceHeaderBounds.isPositive()) {
      drawText(
          context,
          headerRightText,
          priceHeaderBounds,
          layoutHeaderFont,
          colors.text(),
          UiTextAlignment.RIGHT);
    }
    if (emptyMessageBounds.isPositive() && content.rows().isEmpty()) {
      drawText(
          context,
          content.emptyMessage(),
          emptyMessageBounds,
          BODY_FONT,
          colors.text(),
          UiTextAlignment.CENTER);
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
      MarketRailContentV1.RowV1 row = content.rows().get(index);
      UiRect rowRect =
          UiRect.of(
              bounds().x() + 3f,
              rowButton.bounds().y(),
              Math.max(1f, bounds().width() - 10f),
              ROW_HEIGHT);
      boolean hovered = row.id().equals(hoveredRowId);
      int rowSurface =
          row.selected()
              ? TradingWorkstationPaletteV1.mixRgb(colors.surface(), colors.focus(), 0.10f)
              : hovered
                  ? colors.rail()
                  : (index & 1) == 1
                      ? TradingWorkstationPaletteV1.mixRgb(
                          colors.surface(), colors.surfaceAlternate(), 0.28f)
                      : colors.surface();
      if (row.selected()) {
        float large = UiRoundedGlassPaintV1.armorLargeCut(rowRect, 5f);
        float small = UiRoundedGlassPaintV1.armorSmallCut(large);
        UiRoundedGlassPaintV1.fillArmorControl(
            context, rowRect, large, small, large, small, rowSurface, 1f, colors.focus(), 0.56f);
      } else if (hovered) {
        float large = UiRoundedGlassPaintV1.armorLargeCut(rowRect, 5f);
        float small = UiRoundedGlassPaintV1.armorSmallCut(large);
        UiRoundedGlassPaintV1.fillArmorControl(
            context, rowRect, large, small, large, small, rowSurface, 1f, colors.focus(), 0.24f);
      } else if ((index & 1) == 1) {
        UiRoundedGlassPaintV1.fillArmor(context, rowRect, rowSurface, 0.56f, 5f);
      }
      if (!row.selected()) {
        // 行分隔线承担表格扫描节奏，避免靠大圆角底板分隔每个条目。
        context.fill(
            UiRect.of(rowRect.x() + 4f, rowRect.bottom() - 1f, rowRect.width() - 8f, 1f),
            colors.border(),
            0.16f);
      }
      int tone = colors.readableText(row.tone().argb(), rowSurface);
      UiRect nameRect = nameBounds.get(row.id());
      if (nameRect != null) {
        int preferredName =
            row.nameColorArgb() != 0
                ? row.nameColorArgb()
                : row.selected() ? colors.focus() : colors.text();
        int nameColor = colors.ensureContrast(preferredName, rowSurface, 7.0d);
        drawText(context, row.name(), nameRect, NAME_FONT, nameColor, UiTextAlignment.LEFT);
      }
      UiRect priceRect = priceBounds.get(row.id());
      if (priceRect != null && !row.priceText().isEmpty()) {
        drawText(
            context,
            row.priceText(),
            priceRect,
            VALUE_FONT,
            colors.readableText(row.selected() ? colors.focus() : colors.text(), rowSurface),
            UiTextAlignment.RIGHT);
      }
      UiRect tagRect = assetTagBounds.get(row.id());
      if (tagRect != null && !row.assetTag().isEmpty()) {
        int rawTagTone = row.assetTone().argb();
        int tagSurface = TradingWorkstationPaletteV1.mixRgb(rowSurface, rawTagTone, 0.16f);
        int tagTone = colors.readableText(rawTagTone, tagSurface);
        // 资产类型小签的左栏宽度很紧，仍使用压缩到 0.72 倍的三层装甲边；
        // 语义色按真实行面层预合成，保证标签底色与可读文字色来自同一个结果。
        UiRoundedGlassPaintV1.fillPanel(context, tagRect, tagSurface, 1f, 3f, rawTagTone, 0.42f);
        context.pushClip(tagRect);
        try {
          context.drawText(
              row.assetTag(), tagRect, ASSET_TAG_FONT, tagTone, 0.95f, UiTextAlignment.CENTER);
        } finally {
          context.popClip();
        }
      }
      UiRect metaRect = metaBounds.get(row.id());
      if (metaRect != null && !row.metaText().isEmpty()) {
        String shown = displayMeta.get(row.id());
        if (shown == null) {
          shown = row.metaText();
        }
        drawText(
            context,
            shown,
            metaRect,
            layoutMetaFont,
            colors.readableText(colors.mutedText(), rowSurface),
            UiTextAlignment.LEFT);
      }
      UiRect changeRect = changeBounds.get(row.id());
      if (changeRect != null && !row.changeText().isEmpty()) {
        drawText(
            context,
            row.changeText(),
            changeRect,
            VALUE_FONT,
            row.tone() == MarketRailContentV1.ToneV1.TEXT ? colors.mutedText() : tone,
            UiTextAlignment.RIGHT);
      }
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

  /** 副行优先保留“势力名”，仅在列宽足够时追加“ · 代码”，永不换行。 */
  private String chooseMetaFont(
      UiTextMeasureContext context, int capacity, boolean compact, int leftWidth) {
    String[] candidates =
        compact
            ? new String[] {COMPACT_META_FONT, SMALL_META_FONT}
            : new String[] {BODY_FONT, COMPACT_META_FONT, SMALL_META_FONT};
    String chosen = candidates[candidates.length - 1];
    for (String candidate : candidates) {
      boolean fits = true;
      for (int index = 0; index < capacity; index++) {
        MarketRailContentV1.RowV1 row = content.rows().get(index);
        float tagWidth =
            row.assetTag().isEmpty()
                ? 0f
                : context.textWidth(row.assetTag(), ASSET_TAG_FONT)
                    + ASSET_TAG_PADDING * 2
                    + ASSET_TAG_GAP;
        float metaWidth = context.textWidth(factionPart(row.metaText()), candidate);
        if (tagWidth + metaWidth > leftWidth) {
          fits = false;
          break;
        }
      }
      chosen = candidate;
      if (fits) {
        break;
      }
    }
    return chosen;
  }

  private static String factionPart(String meta) {
    if (meta == null || meta.isEmpty()) {
      return "";
    }
    int separator = meta.lastIndexOf(" · ");
    return separator > 0 ? meta.substring(0, separator) : meta;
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

  private MarketRailContentV1.RowV1 rowAt(int slot) {
    if (slot < 0 || slot >= content.rows().size()) {
      return null;
    }
    Button button = rowButtons.get(slot);
    if (!button.isEnabled() || !button.bounds().isPositive()) {
      return null;
    }
    return content.rows().get(slot);
  }

  private int requireRowIndex(String id) {
    for (int index = 0; index < content.rows().size(); index++) {
      if (content.rows().get(index).id().equals(id)) {
        return index;
      }
    }
    throw new IllegalArgumentException("unknown market rail row: " + id);
  }

  private String rowIdAt(float x, float y) {
    if (!rowsAreaBounds.isPositive() || !rowsAreaBounds.contains(x, y)) {
      return "";
    }
    for (int index = 0; index < rowButtons.size(); index++) {
      UiRect bounds = rowButtons.get(index).bounds();
      if (bounds.isPositive()
          && x >= bounds.x()
          && x < bounds.right()
          && y >= bounds.y()
          && y < bounds.bottom()) {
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

  private static Button createActionButton(
      MarketRailContentV1.ActionV1 action, int height, boolean tab) {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    int textArgb;
    int selectedTextArgb;
    if (tab) {
      textArgb = action.selected() ? colors.inkFor(colors.primaryAction()) : colors.text();
      selectedTextArgb = colors.inkFor(colors.primaryAction());
    } else {
      textArgb = action.tone().argb();
      selectedTextArgb = action.tone().argb();
    }
    // 页签与筛选工具项由 MarketRailViewV1 统一绘制低圆角表格底板；
    // Button 只负责文字、焦点和真实命中，避免每项再套一层胶囊 chrome。
    Button button =
        new Button(
            UiStyle.of().height(height).padding(4),
            action.label(),
            UiTextStyle.singleLine(TITLE_FONT, 14)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 2)
                .ellipsize(false),
            textArgb,
            selectedTextArgb,
            ignored -> {
              action.activation().run();
              return true;
            },
            false);
    button.setEnabled(action.enabled());
    button.setSelected(action.selected());
    return button;
  }

  private Button selectedTab() {
    for (Button button : tabButtons) {
      if (button.isSelected() && button.isEnabled()) {
        return button;
      }
    }
    return null;
  }

  private static UiRect railControlSurface(UiRect bounds) {
    return UiRect.of(
        bounds.x() + 1f,
        bounds.y() + 1f,
        Math.max(1f, bounds.width() - 2f),
        Math.max(1f, bounds.height() - 2f));
  }

  private static boolean sameActions(
      List<MarketRailContentV1.ActionV1> left, List<MarketRailContentV1.ActionV1> right) {
    if (left.size() != right.size()) {
      return false;
    }
    for (int index = 0; index < left.size(); index++) {
      MarketRailContentV1.ActionV1 before = left.get(index);
      MarketRailContentV1.ActionV1 after = right.get(index);
      if (!before.id().equals(after.id())
          || before.enabled() != after.enabled()
          || before.selected() != after.selected()
          || before.tone() != after.tone()) {
        return false;
      }
    }
    return true;
  }

  private static UiRect boundsFrom(Map<String, UiRect> values, String id, String kind) {
    UiRect bounds = values.get(id);
    if (bounds == null) {
      throw new IllegalArgumentException("unknown market rail " + kind + ": " + id);
    }
    return bounds;
  }

  @Override
  boolean hasTransientAnimation(long nowNanos) {
    return tabSelectionHighlight.hasTransientAnimation(nowNanos)
        || super.hasTransientAnimation(nowNanos);
  }
}
