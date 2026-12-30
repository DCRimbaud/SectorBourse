/*
 * 职责：把 MarketRailContentV1 组合为页签、控制按钮、列头、固定行槽、自选符号和滚动条。
 * 输入/输出：固定宽高与不可变内容输出单一 UiRoot 子树、稳定焦点顺序和局部原地更新。
 * 不变量：行槽与自选槽数量固定；行内容变化只重配现有控件；名称/价格/附加信息/涨跌列不重叠。
 * 边界：不读取运行时、不排序/筛选、不执行交易；滚轮只请求调用方更新可见窗口。
 * 失败语义：非正尺寸在构造期拒绝；页签/控制结构变化时 updateContent 拒绝并要求宿主重建。
 * 最近修改：2026-12-29。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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
  private static final int CONTROL_GAP = 4;
  private static final int SCROLL_BAR_WIDTH = 3;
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
  private UiRect emptyMessageBounds = UiRect.EMPTY;
  private UiRect rowsAreaBounds = UiRect.EMPTY;
  private String hoveredRowId = "";
  private boolean scrollBarHovered;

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

    int rowPoolSize =
        Math.max(1, rowCapacity(height, !content.controls().isEmpty()));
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
    emptyMessageBounds = UiRect.EMPTY;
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
      emptyMessageBounds =
          UiRect.of(
              originX + SIDE_PADDING,
              rowsTop + 6,
              Math.max(1, viewWidth - SIDE_PADDING * 2),
              Math.max(1, Math.min(48, viewHeight - (rowsTop - originY) - 10)));
    }
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      String next = rowIdAt(event.y());
      setHoveredRowId(next);
      setScrollBarHovered(
          rowsAreaBounds.isPositive()
              && event.x() >= bounds().right() - 9f
              && rowsAreaBounds.contains(event.x(), event.y()));
      return false;
    }
    RailScrollV1 scroll = content.scroll();
    if (scroll == null) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.WHEEL
        && bounds().contains(event.x(), event.y())) {
      int rows = Math.round(-event.wheelDelta() * SCROLL_ROWS_PER_NOTCH);
      if (rows == 0 && event.wheelDelta() != 0f) {
        rows = event.wheelDelta() > 0f ? -1 : 1;
      }
      scroll.scrollByRows(rows);
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.KEY_DOWN) {
      if (event.keyCode() == UiInputEventV1.KEY_UP) {
        scroll.scrollByRows(-1);
        return true;
      }
      if (event.keyCode() == UiInputEventV1.KEY_DOWN) {
        scroll.scrollByRows(1);
        return true;
      }
    }
    return false;
  }

  @Override
  protected void onPointerExit() {
    setHoveredRowId("");
    setScrollBarHovered(false);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    context.pushClip(bounds());
    try {
      UiButtonGroupTrackV1.paint(context, tabButtons, 0f);
      UiButtonGroupTrackV1.paint(context, controlButtons, 0f);
      Button selectedTab = selectedTab();
      if (selectedTab != null) {
        float radius = Math.max(1f, UiRoundedGlassPaintV1.controlRadius(context));
        int fill = context.theme().colors().focus();
        UiRect target = groupedSurface(selectedTab.bounds());
        boolean animating;
        if (pendingTabFromIndex >= 0
            && pendingTabFromIndex < tabButtons.size()
            && tabButtons.get(pendingTabFromIndex) != selectedTab) {
          UiRect from = groupedSurface(tabButtons.get(pendingTabFromIndex).bounds());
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
      paintScrollbar(context);
      super.paint(context);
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
    int total = gapTotal;
    for (int index = 0; index < controlButtons.size(); index++) {
      int measured =
          controlButtons
              .get(index)
              .measure(MeasureSpec.unspecified(), MeasureSpec.exactly(CONTROLS_HEIGHT), context)
              .width();
      preferred[index] = Math.max(34, Math.min(96, measured));
      total += preferred[index];
    }
    float scale = total > available ? available / (float) total : 1f;
    int x = originX + SIDE_PADDING;
    for (int index = 0; index < controlButtons.size(); index++) {
      int controlWidth = Math.max(1, Math.round(preferred[index] * scale));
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
    if (nameHeaderBounds.isPositive()) {
      drawText(
          context,
          content.nameHeader(),
          nameHeaderBounds,
          BODY_FONT,
          colors.mutedText(),
          UiTextAlignment.LEFT);
    }
    if (priceHeaderBounds.isPositive()) {
      drawText(
          context,
          headerRightText,
          priceHeaderBounds,
          layoutHeaderFont,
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
      MarketRailContentV1.RowV1 row = content.rows().get(index);
      UiRect rowRect =
          UiRect.of(
              bounds().x() + 3f,
              rowButton.bounds().y(),
              Math.max(1f, bounds().width() - 7f),
              ROW_HEIGHT);
      boolean hovered = row.id().equals(hoveredRowId);
      if (row.selected()) {
        context.fillRounded(rowRect, 14f, colors.surface(), 0.96f);
        context.fillRounded(rowRect, 14f, colors.focus(), 0.10f);
        context.fillRounded(
            UiRect.of(rowRect.x() + 5f, rowRect.y() + 6f, 4f, Math.max(1f, rowRect.height() - 12f)),
            2f,
            colors.focus(),
            0.94f);
      } else if (hovered) {
        context.fillRounded(rowRect, 14f, colors.rail(), 0.54f);
        context.strokeRounded(rowRect, 14f, colors.focus(), 1f, 0.22f);
      } else if ((index & 1) == 1) {
        context.fillRounded(rowRect, 14f, colors.surfaceAlternate(), 0.26f);
      }
      int tone = row.tone().argb();
      UiRect nameRect = nameBounds.get(row.id());
      if (nameRect != null) {
        int nameColor =
            row.nameColorArgb() != 0
                ? row.nameColorArgb()
                : row.selected() ? colors.focus() : colors.text();
        drawText(context, row.name(), nameRect, NAME_FONT, nameColor, UiTextAlignment.LEFT);
      }
      UiRect priceRect = priceBounds.get(row.id());
      if (priceRect != null && !row.priceText().isEmpty()) {
        drawText(
            context,
            row.priceText(),
            priceRect,
            VALUE_FONT,
            row.selected() ? colors.focus() : colors.text(),
            UiTextAlignment.RIGHT);
      }
      UiRect tagRect = assetTagBounds.get(row.id());
      if (tagRect != null && !row.assetTag().isEmpty()) {
        int tagTone = row.assetTone().argb();
        context.fillRounded(tagRect, 8f, tagTone, 0.13f);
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
            context, shown, metaRect, layoutMetaFont, colors.mutedText(), UiTextAlignment.LEFT);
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
    if (scroll == null || !scroll.scrollable() || !rowsAreaBounds.isPositive()) {
      return;
    }
    float trackHeight = Math.max(1f, rowsAreaBounds.height() - 2f);
    UiRect track =
        UiRect.of(
            bounds().right() - 5f, rowsAreaBounds.y() + 1f, SCROLL_BAR_WIDTH, trackHeight);
    context.fillRounded(track, 1.5f, context.theme().colors().border(), 0.32f);
    float thumbHeight =
        Math.max(18f, Math.min(trackHeight, trackHeight * scroll.visibleFraction()));
    float thumbY = track.y() + (trackHeight - thumbHeight) * scroll.scrollFraction();
    context.fillRounded(
        UiRect.of(track.x(), thumbY, track.width(), thumbHeight),
        1.5f,
        context.theme().colors().mutedText(),
        scrollBarHovered ? 0.90f : 0.58f);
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

  private String rowIdAt(float y) {
    for (int index = 0; index < rowButtons.size(); index++) {
      UiRect bounds = rowButtons.get(index).bounds();
      if (bounds.isPositive() && y >= bounds.y() && y < bounds.bottom()) {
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

  private void setScrollBarHovered(boolean next) {
    if (scrollBarHovered == next) {
      return;
    }
    scrollBarHovered = next;
    invalidate(bounds());
  }

  private static Button createActionButton(
      MarketRailContentV1.ActionV1 action, int height, boolean tab) {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    int textArgb;
    if (tab) {
      textArgb = action.selected() ? colors.focus() : colors.mutedText();
    } else {
      textArgb = action.tone().argb();
    }
    Button button =
        new Button(
            UiStyle.of().height(height).padding(4),
            action.label(),
            UiTextStyle.singleLine(TITLE_FONT, 14)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 2)
                .ellipsize(false),
            textArgb,
            colors.focus(),
            ignored -> {
              action.activation().run();
              return true;
            });
    button.setEnabled(action.enabled());
    button.setSelected(action.selected());
    button.setGrouped(true);
    if (tab) {
      button.setSelectionFillSuppressed(true);
    }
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

  private static UiRect groupedSurface(UiRect bounds) {
    return UiRect.of(
        bounds.x() + 2f,
        bounds.y() + 2f,
        Math.max(1f, bounds.width() - 4f),
        Math.max(1f, bounds.height() - 4f));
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
