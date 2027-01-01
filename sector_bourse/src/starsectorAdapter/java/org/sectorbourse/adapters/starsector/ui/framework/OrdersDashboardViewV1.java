/*
 * 职责：把 OrdersDashboardContentV1 排成 v0.10.0 订单主工作区，并提供筛选、搜索、滚轮与悬停详情。
 * 数据流：固定逻辑视口 + 不可变内容输出指标条、筛选条、双列滚动委托卡和分批执行面板。
 * 不变量：控件与面板严格不重叠；搜索框在内容热更新时不重建；所有委托卡可通过滚轮到达；
 *         只有面板背景避开真实舷窗开口与窗框安全带，壳层保留透明通路。
 * 边界：不读取业务对象、不计算订单或资金；点击只调用内容携带的真实动作。
 * 失败语义：非正尺寸在构造期拒绝；历史模式不得携带分批执行面板。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;

/** 订单主工作区的生产 retained 仪表盘。 */
public final class OrdersDashboardViewV1 extends UiContainer implements RetainedPageViewV1 {
  private static final float BACKDROP_RADIUS = 18f;
  private static final float CARD_RADIUS = 10f;
  private static final float PAD = 8f;
  private static final float GAP = 10f;
  private static final float METRIC_GAP = 8f;
  private static final float FILTER_HEIGHT = 40f;
  private static final float PANEL_FRAME_CLEARANCE =
      TradingWorkstationPortholeV1.FRAME_OUTER_OFFSET + 0.5f;

  private final int width;
  private final int height;
  private final MetricsNode metricsNode;
  private final FilterBarNode filterBar;
  private final CardsPanel cardsPanel;
  private final ExecutionPanel executionPanel;
  private final List<UiNode> focusTargets;
  private OrdersDashboardContentV1 content;
  private UiRect metricsRect = UiRect.EMPTY;
  private UiRect filterRect = UiRect.EMPTY;
  private UiRect cardsRect = UiRect.EMPTY;
  private UiRect executionRect = UiRect.EMPTY;
  private List<UiRect> portholes = Collections.emptyList();

  public OrdersDashboardViewV1(int width, int height, OrdersDashboardContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("orders dashboard requires positive size");
    }
    this.width = width;
    this.height = height;
    this.content = Objects.requireNonNull(content, "content");
    UiProductionDataChainV1.bindField(this, "orders.dashboard");
    UiProductionDataChainV1.bindField(this, "orders.rows");
    UiProductionDataChainV1.bindField(this, "orders.total_count");
    UiProductionDataChainV1.bindField(this, "orders.visible_count");
    UiProductionDataChainV1.bindField(this, "orders.filters");

    metricsNode = new MetricsNode(this.content.metrics());
    filterBar = new FilterBarNode(this.content);
    cardsPanel = new CardsPanel(this.content);
    executionPanel = new ExecutionPanel(this.content);
    addChild(metricsNode);
    addChild(filterBar);
    addChild(cardsPanel);
    if (!this.content.history()) {
      addChild(executionPanel);
    }

    List<UiNode> targets = new ArrayList<UiNode>();
    targets.addAll(filterBar.focusTargets());
    focusTargets = Collections.unmodifiableList(targets);
  }

  /**
   * 在同一页面形态内替换内容；搜索输入通过此入口更新指标、筛选选中态与卡片，而不重建输入框。
   *
   * @return 历史/活动切换等需要改变子节点集合时返回 false，调用方应走完整页面重建
   */
  public boolean updateContent(OrdersDashboardContentV1 next) {
    OrdersDashboardContentV1 checked = Objects.requireNonNull(next, "next");
    if (checked.history() != content.history()
        || (checked.history() == false && children().size() < 4)) {
      return false;
    }
    content = checked;
    metricsNode.setContent(checked.metrics());
    filterBar.updateContent(checked);
    cardsPanel.updateContent(checked);
    if (!checked.history()) {
      executionPanel.updateContent(checked);
    }
    invalidateLayout();
    return true;
  }

  @Override
  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  public TradingTextFieldV1 searchField() {
    return filterBar.searchField();
  }

  public boolean searchShouldFocus() {
    return content.search().initialFocused();
  }

  /** 预览专用：把第一张卡置为悬停样本，仅改变提示显示，不改变真实指针状态。 */
  public void setPreviewHoveredCardId(String orderId) {
    cardsPanel.setForcedHoveredCardId(orderId);
  }

  @Override
  public List<UiRect> portholeBoundsList() {
    return portholes;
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
    float metricH = clamp(innerH * 0.11f, 84f, 92f);
    float batchH = content.history() ? 0f : clamp(innerH * 0.20f, 136f, 168f);
    float gaps = GAP * (content.history() ? 2f : 3f);
    float listH = Math.max(200f, innerH - metricH - FILTER_HEIGHT - batchH - gaps);

    metricsRect = UiRect.of(innerX, innerY, innerW, metricH);
    filterRect = UiRect.of(innerX, metricsRect.bottom() + GAP, innerW, FILTER_HEIGHT);
    cardsRect = UiRect.of(innerX, filterRect.bottom() + GAP, innerW, listH);
    if (!content.history()) {
      executionRect = UiRect.of(innerX, cardsRect.bottom() + GAP, innerW, Math.max(120f, batchH));
    } else {
      executionRect = UiRect.EMPTY;
    }

    UiLayoutPass.layoutChild(metricsNode, metricsRect, context);
    UiLayoutPass.layoutChild(filterBar, filterRect, context);
    UiLayoutPass.layoutChild(cardsPanel, cardsRect, context);
    if (!content.history()) {
      UiLayoutPass.layoutChild(executionPanel, executionRect, context);
    }

    List<UiRect> holes = new ArrayList<UiRect>(2);
    UiRect first = cardsPanel.actualPortholeBounds();
    if (first.isPositive()) {
      // 子节点在各自 onLayout 中已用分配到的页面坐标计算开口，不能再叠加一次自身原点。
      holes.add(first);
    }
    if (!content.history()) {
      UiRect second = executionPanel.actualPortholeBounds();
      if (second.isPositive()) {
        holes.add(second);
      }
    }
    portholes = Collections.unmodifiableList(holes);
  }

  @Override
  public void paint(UiRenderContext context) {
    UiTheme.Colors colors = context.theme().colors();
    UiRect outer =
        UiRect.hostBounds(bounds().x(), bounds().y(), bounds().width(), bounds().height());
    UiRect holeA = null;
    UiRect holeB = null;
    if (!portholes.isEmpty()) {
      holeA = expand(portholes.get(0), PANEL_FRAME_CLEARANCE);
    }
    if (portholes.size() > 1) {
      holeB = expand(portholes.get(1), PANEL_FRAME_CLEARANCE);
    }
    OrdersDashboardUiSupportV1.paintPanelWithHoles(
        context, outer, BACKDROP_RADIUS, colors.surfaceAlternate(), 0.96f, holeA, holeB);
    super.paint(context);
  }

  /** 顶部四张指标卡；内容替换只更新预备好的文本，不重建节点。 */
  private static final class MetricsNode extends UiNode {
    private List<OrdersDashboardContentV1.MetricV1> metrics;
    private AccountDashboardUiSupportV1.PreparedText[] labels;
    private AccountDashboardUiSupportV1.PreparedText[] values;
    private AccountDashboardUiSupportV1.PreparedText[] baselines;
    private UiRect[] tiles = new UiRect[4];

    MetricsNode(List<OrdersDashboardContentV1.MetricV1> metrics) {
      super(UiStyle.of());
      setContent(metrics);
    }

    void setContent(List<OrdersDashboardContentV1.MetricV1> next) {
      metrics =
          Collections.unmodifiableList(new ArrayList<OrdersDashboardContentV1.MetricV1>(next));
      labels = new AccountDashboardUiSupportV1.PreparedText[4];
      values = new AccountDashboardUiSupportV1.PreparedText[4];
      baselines = new AccountDashboardUiSupportV1.PreparedText[4];
      for (int index = 0; index < 4; index++) {
        OrdersDashboardContentV1.MetricV1 metric = metrics.get(index);
        labels[index] = AccountDashboardUiSupportV1.left(metric.label(), "default12", 16);
        values[index] = AccountDashboardUiSupportV1.left(metric.value(), "default22bold", 28);
        baselines[index] = AccountDashboardUiSupportV1.right(metric.baseline(), "default11", 14);
      }
      invalidateLayout();
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 400, 84);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      float tileW = Math.max(1f, (assignedBounds.width() - METRIC_GAP * 3f) / 4f);
      for (int index = 0; index < 4; index++) {
        tiles[index] =
            UiRect.of(
                assignedBounds.x() + index * (tileW + METRIC_GAP),
                assignedBounds.y(),
                tileW,
                assignedBounds.height());
        // 冷色单一边框替代旧暖色角块，整张卡都可用于标签、金额和基准值，不再预留装饰宽度。
        int textWidth = Math.max(1, Math.round(tileW - 32f));
        labels[index].layout(textWidth, context);
        values[index].layout(textWidth, context);
        baselines[index].layout(textWidth, context);
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      UiTheme.Colors colors = context.theme().colors();
      for (int index = 0; index < 4; index++) {
        UiRect tile = tiles[index];
        AccountDashboardUiSupportV1.paintPanel(context, tile, CARD_RADIUS, index == 0);
        float textWidth = Math.max(1f, tile.width() - 28f);
        labels[index].draw(
            context, tile.x() + 14f, tile.y() + 9f, textWidth, 19f, colors.mutedText(), 1f);
        values[index].draw(
            context,
            tile.x() + 14f,
            tile.y() + 31f,
            textWidth,
            31f,
            metrics.get(index).valueTone().argb(colors),
            1f);
        baselines[index].draw(
            context,
            tile.x() + 14f,
            tile.bottom() - 26f,
            tile.width() - 28f,
            17f,
            colors.mutedText(),
            1f);
      }
    }
  }

  /** 页签、状态筛选、搜索框和最近排序控件。 */
  private static final class FilterBarNode extends UiContainer {
    private OrdersDashboardContentV1 content;
    private final Button[] tabButtons = new Button[2];
    private final Button[] filterButtons = new Button[5];
    private final Button recentButton;
    private final TradingTextFieldV1 searchField;
    private final List<UiNode> focusTargets;
    private UiRect tabRect = UiRect.EMPTY;
    private final UiRect[] filterRects = new UiRect[5];
    private UiRect searchRect = UiRect.EMPTY;
    private UiRect recentRect = UiRect.EMPTY;

    FilterBarNode(OrdersDashboardContentV1 initial) {
      super(UiStyle.of());
      content = Objects.requireNonNull(initial, "initial");
      UiTheme.Colors colors = UiTheme.defaults().colors();
      for (int index = 0; index < tabButtons.length; index++) {
        final int slot = index;
        tabButtons[index] =
            new Button(
                UiStyle.of().padding(4),
                initial.viewTabs().get(index).label(),
                UiTextStyle.singleLine("default12", 16).alignment(UiTextAlignment.CENTER),
                colors.mutedText(),
                colors.inkFor(colors.primaryAction()),
                ignored -> {
                  OrdersDashboardContentV1.ActionV1 action = currentTab(slot);
                  if (action == null || !action.enabled()) {
                    return false;
                  }
                  action.activation().run();
                  return true;
                },
                false);
        addChild(tabButtons[index]);
        UiProductionDataChainV1.bindControl(tabButtons[index], "orders-tab-" + index);
      }
      for (int index = 0; index < filterButtons.length; index++) {
        final int slot = index;
        filterButtons[index] =
            new Button(
                UiStyle.of().padding(4),
                "",
                UiTextStyle.singleLine("default11", 15).alignment(UiTextAlignment.CENTER),
                colors.mutedText(),
                colors.focus(),
                ignored -> {
                  OrdersDashboardContentV1.ActionV1 action = currentFilter(slot);
                  if (action == null || !action.enabled()) {
                    return false;
                  }
                  action.activation().run();
                  return true;
                },
                false);
        filterButtons[index].setEnabled(false);
        addChild(filterButtons[index]);
        UiProductionDataChainV1.bindControl(filterButtons[index], "orders-filter-" + index);
      }
      recentButton =
          new Button(
              UiStyle.of().padding(4),
              initial.recentAction().label(),
              UiTextStyle.singleLine("default11", 15).alignment(UiTextAlignment.CENTER),
              colors.mutedText(),
              colors.focus(),
              ignored -> {
                OrdersDashboardContentV1.ActionV1 action = content.recentAction();
                if (!action.enabled()) {
                  return false;
                }
                action.activation().run();
                return true;
              },
              false);
      addChild(recentButton);
      UiProductionDataChainV1.bindControl(recentButton, "orders-sort-recent");

      OrdersDashboardContentV1.SearchV1 search = initial.search();
      TextInputStateV1 searchState =
          new TextInputStateV1(search.initialText(), 64, TextInputStateV1.ModeV1.TEXT);
      searchState.blur();
      if (search.initialFocused()) {
        searchState.focusAtEnd();
      }
      searchField =
          new TradingTextFieldV1(
              UiStyle.of().height(26).padding(4),
              searchState,
              search.placeholder(),
              UiTextStyle.singleLine("default11", 14).ellipsize(true),
              value -> content.search().listener().changed(value),
              value -> content.search().listener().submitted(value),
              () -> content.search().listener().cancelled());
      searchField.setEnabled(search.enabled());
      addChild(searchField);
      UiProductionDataChainV1.bindControl(searchField, "orders-search");
      List<UiNode> targets = new ArrayList<UiNode>();
      Collections.addAll(targets, tabButtons);
      Collections.addAll(targets, filterButtons);
      targets.add(recentButton);
      targets.add(searchField);
      focusTargets = Collections.unmodifiableList(targets);
      updateContent(initial);
    }

    void updateContent(OrdersDashboardContentV1 next) {
      content = Objects.requireNonNull(next, "next");
      for (int index = 0; index < tabButtons.length; index++) {
        OrdersDashboardContentV1.ActionV1 action = content.viewTabs().get(index);
        tabButtons[index].setLabel(action.label());
        tabButtons[index].setEnabled(action.enabled());
        tabButtons[index].setSelected(action.selected());
      }
      for (int index = 0; index < filterButtons.length; index++) {
        OrdersDashboardContentV1.ActionV1 action =
            index < content.filters().size() ? content.filters().get(index) : null;
        filterButtons[index].setLabel(action == null ? "" : action.label());
        filterButtons[index].setEnabled(action != null && action.enabled());
        filterButtons[index].setSelected(action != null && action.selected());
      }
      recentButton.setLabel(content.recentAction().label());
      recentButton.setEnabled(content.recentAction().enabled());
      recentButton.setSelected(content.recentAction().selected());
      if (!searchField.isFocused() && !content.search().initialText().equals(searchField.text())) {
        searchField.setText(content.search().initialText());
      }
      searchField.setEnabled(content.search().enabled());
      invalidateLayout();
    }

    List<UiNode> focusTargets() {
      return focusTargets;
    }

    TradingTextFieldV1 searchField() {
      return searchField;
    }

    private OrdersDashboardContentV1.ActionV1 currentTab(int index) {
      return index >= 0 && index < content.viewTabs().size() ? content.viewTabs().get(index) : null;
    }

    private OrdersDashboardContentV1.ActionV1 currentFilter(int index) {
      return index >= 0 && index < content.filters().size() ? content.filters().get(index) : null;
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 400, 40);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      float x = assignedBounds.x();
      float y = assignedBounds.y();
      float w = assignedBounds.width();
      float h = assignedBounds.height();
      tabRect = UiRect.of(x + 8f, y + 6f, 136f, Math.max(24f, h - 12f));
      float eachTab = tabRect.width() * 0.5f;
      UiLayoutPass.layoutChild(
          tabButtons[0], UiRect.of(tabRect.x(), tabRect.y(), eachTab, tabRect.height()), context);
      UiLayoutPass.layoutChild(
          tabButtons[1],
          UiRect.of(tabRect.x() + eachTab, tabRect.y(), eachTab, tabRect.height()),
          context);

      recentRect = UiRect.of(x + w - 84f, y + 7f, 68f, Math.max(22f, h - 14f));
      UiLayoutPass.layoutChild(recentButton, recentRect, context);
      float searchW = Math.min(210f, Math.max(140f, w - 156f - 260f - 110f));
      searchRect =
          UiRect.of(recentRect.x() - 8f - searchW, y + 7f, searchW, Math.max(22f, h - 14f));
      UiLayoutPass.layoutChild(searchField, searchRect, context);

      float cursor = x + 156f;
      float availableRight = searchRect.x() - 8f;
      float[] widths = new float[filterButtons.length];
      float total = 0f;
      for (int index = 0; index < filterButtons.length; index++) {
        OrdersDashboardContentV1.ActionV1 action = currentFilter(index);
        if (action == null) {
          widths[index] = 0f;
          continue;
        }
        // 筛选按钮必须先容纳当前语言真实文本；固定 76/66px 在英文 Cancelled 2 上必然截断。
        // Button 测得的是文字加自身 8px 内边距，再留 8px 呼吸空间；64px 下限维持短标签节奏。
        float measured =
            filterButtons[index]
                .measure(MeasureSpec.unspecified(), MeasureSpec.unspecified(), context)
                .width();
        widths[index] = Math.max(64f, Math.round(measured) + 8f);
        if (widths[index] > 0f) {
          total += widths[index] + 4f;
        }
      }
      float maximum = Math.max(1f, availableRight - cursor);
      float scale = total > maximum && total > 0f ? Math.max(0.72f, maximum / total) : 1f;
      for (int index = 0; index < filterButtons.length; index++) {
        if (widths[index] <= 0f) {
          filterRects[index] = UiRect.EMPTY;
          UiLayoutPass.layoutChild(filterButtons[index], UiRect.EMPTY, context);
          continue;
        }
        float width = widths[index] * scale;
        if (cursor + width > availableRight) {
          width = Math.max(0f, availableRight - cursor);
        }
        filterRects[index] = UiRect.of(cursor, y + 7f, width, Math.max(22f, h - 14f));
        UiLayoutPass.layoutChild(filterButtons[index], filterRects[index], context);
        cursor += width + 4f;
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      UiTheme.Colors colors = context.theme().colors();
      AccountDashboardUiSupportV1.paintPanel(context, bounds(), CARD_RADIUS, false);
      float tabRadius = Math.max(3f, Math.min(8f, tabRect.height() * 0.32f));
      // 页签轨道改成下沉凹槽，选中的凸起页签才真正像从壳体上托起的一块装甲。
      UiRoundedGlassPaintV1.groove(context, tabRect, tabRadius);
      int selectedTab = -1;
      for (int index = 0; index < 2; index++) {
        if (content.viewTabs().get(index).selected()) {
          selectedTab = index;
        }
      }
      if (selectedTab >= 0) {
        UiRect selected =
            UiRect.of(
                tabButtons[selectedTab].bounds().x() + 2f,
                tabRect.y() + 2f,
                tabButtons[selectedTab].bounds().width() - 4f,
                tabRect.height() - 4f);
        float large = UiRoundedGlassPaintV1.armorLargeCut(selected, tabRadius);
        float small = UiRoundedGlassPaintV1.armorSmallCut(large);
        UiRoundedGlassPaintV1.fillArmorControl(
            context,
            selected,
            large,
            small,
            large,
            small,
            colors.primaryAction(),
            0.98f,
            colors.focus(),
            0.12f);
      }
      for (int index = 0; index < filterButtons.length; index++) {
        UiRect chip = filterRects[index];
        if (!chip.isPositive()) {
          continue;
        }
        OrdersDashboardContentV1.ActionV1 action = content.filters().get(index);
        int chipSurface =
            action.selected()
                ? paletteMix(colors.surface(), colors.focus(), 0.14f)
                : colors.surface();
        float chipLarge = UiRoundedGlassPaintV1.armorLargeCut(chip, 6f);
        float chipSmall = UiRoundedGlassPaintV1.armorSmallCut(chipLarge);
        UiRoundedGlassPaintV1.fillArmorControl(
            context,
            chip,
            chipLarge,
            chipSmall,
            chipLarge,
            chipSmall,
            chipSurface,
            0.98f,
            colors.focus(),
            action.selected() ? 0.42f : 0.06f);
      }
      OrdersDashboardContentV1.ActionV1 recent = content.recentAction();
      float recentLarge = UiRoundedGlassPaintV1.armorLargeCut(recentRect, 6f);
      float recentSmall = UiRoundedGlassPaintV1.armorSmallCut(recentLarge);
      UiRoundedGlassPaintV1.fillArmorControl(
          context,
          recentRect,
          recentLarge,
          recentSmall,
          recentLarge,
          recentSmall,
          colors.surface(),
          0.98f,
          colors.focus(),
          recent.selected() ? 0.44f : 0.06f);
      // 搜索框由 TradingTextFieldV1 自己绘制下沉装甲外圈；父级不再预铺一层平底和细线，
      // 否则输入面半透明时会把旧轮廓透出来形成双框。
      super.paint(context);
    }
  }

  /** 可滚动的双列委托卡面板，包含悬停详情与一个可选空槽舷窗。 */
  private static final class CardsPanel extends UiContainer {
    private OrdersDashboardContentV1 content;
    private final ScrollView scrollView;
    private final CardsBody body;
    private AccountDashboardUiSupportV1.PreparedText title;
    private AccountDashboardUiSupportV1.PreparedText count;
    private AccountDashboardUiSupportV1.PreparedText hint;
    private AccountDashboardUiSupportV1.PreparedText empty;
    private UiRect viewportRect = UiRect.EMPTY;
    private UiRect actualHole = UiRect.EMPTY;
    private String forcedHoveredCardId = "";
    private float rowHeight = 86f;

    CardsPanel(OrdersDashboardContentV1 initial) {
      super(UiStyle.of());
      content = initial;
      body = new CardsBody();
      // 构造阶段也必须灌入首批卡片；updateContent 只在后续搜索/筛选热更新时调用。
      body.setCards(initial.cards());
      UiProductionDataChainV1.bindControl(body, "@orders-card-select");
      scrollView = new ScrollView(UiStyle.of().fillWidth(true).fillHeight(true), body);
      addChild(scrollView);
      prepareTexts(initial);
    }

    void updateContent(OrdersDashboardContentV1 next) {
      content = next;
      prepareTexts(next);
      body.setCards(next.cards());
      scrollView.scrollTo(0);
      invalidateLayout();
    }

    void setForcedHoveredCardId(String orderId) {
      forcedHoveredCardId = orderId == null ? "" : orderId;
      invalidate(bounds());
    }

    UiRect actualPortholeBounds() {
      return actualHole;
    }

    private void prepareTexts(OrdersDashboardContentV1 next) {
      title = AccountDashboardUiSupportV1.left(next.listTitle(), "default15bold", 20);
      count = AccountDashboardUiSupportV1.center(next.listCountLabel(), "default11", 16);
      hint = AccountDashboardUiSupportV1.right(next.listHint(), "default11", 16);
      empty = AccountDashboardUiSupportV1.center(next.emptyMessage(), "default12", 17);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 400, 260);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      viewportRect =
          UiRect.of(
              assignedBounds.x() + 10f,
              assignedBounds.y() + 44f,
              Math.max(1f, assignedBounds.width() - 20f),
              Math.max(1f, assignedBounds.height() - 54f));
      rowHeight = Math.max(86f, (viewportRect.height() - 24f) / 4f);
      body.configure(rowHeight);
      UiLayoutPass.layoutChild(scrollView, viewportRect, context);

      actualHole = UiRect.EMPTY;
      int countCards = content.cards().size();
      if (!content.history() && countCards < 8 && (countCards & 1) == 1) {
        int slot = countCards;
        int column = slot % 2;
        int row = slot / 2;
        float cardW = Math.max(1f, (viewportRect.width() - 10f) * 0.5f);
        UiRect candidate =
            UiRect.of(
                viewportRect.x() + column * (cardW + 10f) + 8f,
                viewportRect.y() + row * (rowHeight + 8f) + 5f,
                Math.max(1f, cardW - 16f),
                Math.max(1f, rowHeight - 10f));
        if (candidate.width() >= TradingWorkstationPortholeV1.MIN_VISIBLE_WIDTH
            && candidate.height() >= TradingWorkstationPortholeV1.MIN_VISIBLE_HEIGHT
            && candidate.right() <= assignedBounds.right() - 8f
            && candidate.bottom() <= assignedBounds.bottom() - 8f) {
          actualHole = candidate;
        }
      }
      title.layout(110, context);
      count.layout(46, context);
      hint.layout(130, context);
      empty.layout(Math.max(1, Math.round(assignedBounds.width() - 60f)), context);
    }

    @Override
    public void paint(UiRenderContext context) {
      UiTheme.Colors colors = context.theme().colors();
      UiRect panel =
          UiRect.hostBounds(bounds().x(), bounds().y(), bounds().width(), bounds().height());
      // 子面板各自承载一个舷窗，沿切角外框扣除圆角内孔，孔外四角仍保持面板底色，
      // 避免矩形开孔在外框切角外露出壳层黑角。
      OrdersDashboardUiSupportV1.paintPanelWithArmorHole(
          context, panel, 12f, colors.surface(), 1f, actualHole);
      float titleWidth = Math.max(1f, title.measuredWidth() + 1f);
      title.draw(context, panel.x() + 16f, panel.y() + 9f, titleWidth, 24f, colors.text(), 1f);
      UiRect countChip = UiRect.of(panel.x() + 16f + titleWidth + 6f, panel.y() + 10f, 30f, 23f);
      // 卡片数徽章与面板标题处于同一视线，使用压缩三层装甲边；Rail 面层保持不透明，
      // 数字仍以 mutedText 在真实面层上检查对比度，不靠细框把徽章和背景区分开。
      UiRoundedGlassPaintV1.fillPanel(
          context, countChip, colors.rail(), 1f, 6f, colors.border(), 0.10f);
      count.draw(
          context,
          countChip.x() + 3f,
          countChip.y() + 3f,
          countChip.width() - 6f,
          countChip.height() - 6f,
          colors.mutedText(),
          1f);
      hint.draw(context, panel.right() - 146f, panel.y() + 10f, 130f, 20f, colors.mutedText(), 1f);
      super.paint(context);
      if (content.cards().isEmpty()) {
        empty.draw(
            context,
            viewportRect.x() + 20f,
            viewportRect.y() + Math.max(20f, viewportRect.height() * 0.42f),
            viewportRect.width() - 40f,
            28f,
            colors.mutedText(),
            1f);
      }
      OrdersDashboardContentV1.OrderCardV1 hovered = hoveredCard();
      if (hovered != null) {
        paintTooltip(context, colors, hovered.tooltip());
      }
    }

    private OrdersDashboardContentV1.OrderCardV1 hoveredCard() {
      String id = body.hoveredCardId().isEmpty() ? forcedHoveredCardId : body.hoveredCardId();
      if (id.isEmpty()) {
        return null;
      }
      for (OrdersDashboardContentV1.OrderCardV1 card : content.cards()) {
        if (card.orderId().equals(id)) {
          return card;
        }
      }
      return null;
    }

    private void paintTooltip(
        UiRenderContext context,
        UiTheme.Colors colors,
        OrdersDashboardContentV1.TooltipV1 tooltip) {
      float width = 260f;
      UiRect box =
          UiRect.of(
              bounds().right() - width - 18f, bounds().y() + 44f + rowHeight + 12f, width, 112f);
      int background = colors.text();
      int foreground = colors.background();
      // 悬停详情是临时浮窗，仍使用完整不透明反色面层；高优先级由三层实体装甲和反色
      // 直接建立，不再用平底外挂第二条细边。foreground 始终按 background 计算对比度。
      UiRoundedGlassPaintV1.fillPanel(context, box, background, 1f, 8f, colors.border(), 0.34f);
      context.pushClip(box);
      try {
        context.drawText(
            tooltip.title(),
            UiRect.of(box.x() + 12f, box.y() + 7f, box.width() - 24f, 16f),
            "default10",
            foreground,
            0.84f,
            UiTextAlignment.LEFT);
        context.drawText(
            tooltip.value(),
            UiRect.of(box.x() + 12f, box.y() + 27f, box.width() - 24f, 24f),
            "default18bold",
            foreground,
            1f,
            UiTextAlignment.LEFT);
        context.drawText(
            tooltip.line1(),
            UiRect.of(box.x() + 12f, box.y() + 55f, box.width() - 24f, 16f),
            "default10",
            foreground,
            0.92f,
            UiTextAlignment.LEFT);
        context.drawText(
            tooltip.line2(),
            UiRect.of(box.x() + 12f, box.y() + 72f, box.width() - 24f, 16f),
            "default10",
            foreground,
            0.76f,
            UiTextAlignment.LEFT);
        context.drawText(
            tooltip.line3(),
            UiRect.of(box.x() + 12f, box.y() + 89f, box.width() - 24f, 16f),
            "default10",
            foreground,
            0.76f,
            UiTextAlignment.LEFT);
      } finally {
        context.popClip();
      }
    }
  }

  /** 双列委托卡的滚动内容节点；按可见区域绘制并把悬停/选择映射回稳定订单 ID。 */
  static final class CardsBody extends UiNode {
    private List<OrdersDashboardContentV1.OrderCardV1> cards = Collections.emptyList();
    private float rowHeight = 86f;
    private String hoveredCardId = "";
    private int pressedIndex = -1;

    CardsBody() {
      super(UiStyle.of().fillWidth(true));
    }

    void setCards(List<OrdersDashboardContentV1.OrderCardV1> next) {
      cards =
          Collections.unmodifiableList(new ArrayList<OrdersDashboardContentV1.OrderCardV1>(next));
      hoveredCardId = "";
      pressedIndex = -1;
      invalidateLayout();
    }

    void configure(float rowHeight) {
      if (Math.abs(this.rowHeight - rowHeight) < 0.01f) {
        return;
      }
      this.rowHeight = rowHeight;
      invalidateLayout();
    }

    String hoveredCardId() {
      return hoveredCardId;
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      int rows = Math.max(1, (cards.size() + 1) / 2);
      int preferredHeight = Math.max(1, Math.round(rows * rowHeight + Math.max(0, rows - 1) * 8f));
      int preferredWidth = widthSpec.mode() == MeasureSpec.Mode.EXACTLY ? widthSpec.size() : 100;
      return UiSizing.resolve(style(), widthSpec, heightSpec, preferredWidth, preferredHeight);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      // 卡片矩形由当前 bounds 与统一列/行公式计算，不需要额外子节点。
    }

    @Override
    public void paint(UiRenderContext context) {
      float cardW = Math.max(1f, (bounds().width() - 10f) * 0.5f);
      for (int index = 0; index < cards.size(); index++) {
        UiRect rect = cardRect(index, cardW);
        if (!context.intersectsClip(rect)) {
          continue;
        }
        paintCard(context, rect, cards.get(index), context.theme().colors());
      }
    }

    @Override
    public boolean handleInput(UiInputEventV1 event) {
      if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
        String next = cardAt(event.x(), event.y());
        if (!hoveredCardId.equals(next)) {
          hoveredCardId = next;
          invalidate(bounds());
        }
        return false;
      }
      if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN) {
        pressedIndex = indexAt(event.x(), event.y());
        return pressedIndex >= 0;
      }
      if (event.kind() == UiInputEventV1.Kind.POINTER_UP && pressedIndex >= 0) {
        int released = indexAt(event.x(), event.y());
        int pressed = pressedIndex;
        pressedIndex = -1;
        if (released == pressed && pressed >= 0 && pressed < cards.size()) {
          cards.get(pressed).select();
        }
        return true;
      }
      return false;
    }

    @Override
    protected void onPointerExit() {
      if (hoveredCardId.isEmpty() && pressedIndex < 0) {
        return;
      }
      hoveredCardId = "";
      pressedIndex = -1;
      invalidate(bounds());
    }

    @Override
    protected void onPointerCaptureCancelled() {
      if (pressedIndex < 0) {
        return;
      }
      // 宿主确认主键已抬起但释放事件丢失时，丢弃挂起卡号，避免后续无关抬起误选旧委托。
      pressedIndex = -1;
      invalidate(bounds());
    }

    /** 返回当前按下挂起的卡是否会在该释放点提交；数据链观察器只在真实完成点击时记录动作。 */
    boolean activatesAt(float x, float y) {
      return pressedIndex >= 0 && indexAt(x, y) == pressedIndex;
    }

    private UiRect cardRect(int index, float cardW) {
      int column = index % 2;
      int row = index / 2;
      return UiRect.of(
          bounds().x() + column * (cardW + 10f),
          bounds().y() + row * (rowHeight + 8f),
          cardW,
          rowHeight);
    }

    private String cardAt(float x, float y) {
      int index = indexAt(x, y);
      return index >= 0 && index < cards.size() ? cards.get(index).orderId() : "";
    }

    private int indexAt(float x, float y) {
      float cardW = Math.max(1f, (bounds().width() - 10f) * 0.5f);
      for (int index = 0; index < cards.size(); index++) {
        if (cardRect(index, cardW).contains(x, y)) {
          return index;
        }
      }
      return -1;
    }

    private void paintCard(
        UiRenderContext context,
        UiRect rect,
        OrdersDashboardContentV1.OrderCardV1 card,
        UiTheme.Colors colors) {
      boolean hovered = card.orderId().equals(hoveredCardId);
      int fill = colors.surface();
      // 卡片大表面始终使用中性层；买卖方向只由侧边标签和进度条等数据部件表达。
      // 把 positive/negative 混进整张卡会在大面积上生成浑浊的棕红/墨绿底色，违反语义色不得溢色的约束。
      float interactionFill = card.selected() ? 0.032f : hovered ? 0.045f : 0f;
      int cardSurface = fill;
      if (interactionFill > 0f) {
        cardSurface = paletteMix(fill, colors.focus(), interactionFill);
      }
      // 选中、悬停和中性卡都使用同一块实体装甲板；状态只改变外圈混色，不再先铺底再描细线。
      UiRoundedGlassPaintV1.fillPanel(
          context,
          rect,
          cardSurface,
          1f,
          10f,
          card.selected() || hovered ? colors.focus() : colors.border(),
          card.selected() ? 0.72f : hovered ? 0.46f : 0.04f);
      UiRect sideChip = UiRect.of(rect.x() + 12f, rect.y() + 12f, 40f, 22f);
      AccountDashboardUiSupportV1.paintSoftChip(
          context, sideChip, card.sideTone().semanticTone(), 8f);
      context.drawText(
          card.sideLabel(),
          UiRect.of(sideChip.x() + 4f, sideChip.y() + 4f, sideChip.width() - 8f, 14f),
          "default10bold",
          AccountDashboardUiSupportV1.softChipText(colors, card.sideTone().semanticTone()),
          1f,
          UiTextAlignment.CENTER);
      context.drawText(
          card.companyName(),
          UiRect.of(rect.x() + 64f, rect.y() + 11f, Math.max(80f, rect.width() * 0.46f), 22f),
          "default13bold",
          colors.ensureContrast(card.companyColorArgb(), cardSurface, 7.0d),
          1f,
          UiTextAlignment.LEFT);
      UiRect typeChip = UiRect.of(rect.x() + 12f, rect.y() + 42f, 54f, 22f);
      // 委托类型签位于卡片内部第二行，必须比父卡低一档；压缩装甲边仍保留冷青外沿与
      // 银蓝倒角，但面层只有 Rail 本身，视觉不会与父卡争夺主层级。
      UiRoundedGlassPaintV1.fillPanel(
          context, typeChip, colors.rail(), 1f, 6f, colors.border(), 0.08f);
      context.drawText(
          card.typeLabel(),
          UiRect.of(typeChip.x() + 4f, typeChip.y() + 4f, typeChip.width() - 8f, 14f),
          "default10",
          colors.readableText(colors.mutedText(), cardSurface),
          1f,
          UiTextAlignment.CENTER);
      float progressX = rect.x() + 76f;
      float progressW = Math.max(70f, rect.width() * 0.32f);
      context.drawText(
          card.progressText(),
          UiRect.of(progressX, rect.y() + 44f, progressW, 17f),
          "default10",
          colors.readableText(colors.mutedText(), cardSurface),
          1f,
          UiTextAlignment.LEFT);
      UiRect progressTrack = UiRect.of(progressX, rect.y() + 68f, progressW, 9f);
      AccountDashboardUiSupportV1.paintSemanticProgressTrack(
          context, progressTrack, card.progressFraction(), card.progressTone().semanticTone());
      AccountDashboardUiSupportV1.paintTicks(
          context,
          progressTrack.x() + 3f,
          progressTrack.y() - 2f,
          progressTrack.right() - 3f,
          9,
          progressTrack.height() + 4f,
          colors.border(),
          0.31f);
      float knobX =
          progressTrack.x() + progressTrack.width() * clamp(card.progressFraction(), 0f, 1f);
      UiRoundedGlassPaintV1.fillCircle(
          context,
          knobX,
          progressTrack.y() + progressTrack.height() * 0.5f,
          4.8f,
          colors.surface(),
          1f);
      UiRoundedGlassPaintV1.outlineCircle(
          context,
          knobX,
          progressTrack.y() + progressTrack.height() * 0.5f,
          4.8f,
          AccountDashboardUiSupportV1.semanticProgressFill(
              colors, card.progressTone().semanticTone()),
          0.90f,
          1.2f);
      context.drawText(
          card.priceText(),
          UiRect.of(rect.right() - 110f, rect.y() + 44f, 96f, 19f),
          "default12bold",
          colors.readableText(colors.text(), cardSurface),
          1f,
          UiTextAlignment.RIGHT);
      UiRect statusChip = UiRect.of(rect.right() - 86f, rect.y() + 12f, 74f, 22f);
      AccountDashboardUiSupportV1.paintSoftChip(
          context, statusChip, card.statusTone().semanticTone(), 8f);
      context.drawText(
          card.statusLabel(),
          UiRect.of(statusChip.x() + 4f, statusChip.y() + 4f, statusChip.width() - 8f, 14f),
          "default10",
          AccountDashboardUiSupportV1.softChipText(colors, card.statusTone().semanticTone()),
          1f,
          UiTextAlignment.CENTER);
      context.drawText(
          card.footerLeft(),
          UiRect.of(rect.x() + 12f, rect.bottom() - 25f, rect.width() * 0.46f, 17f),
          "default10",
          colors.readableText(colors.mutedText(), cardSurface),
          1f,
          UiTextAlignment.LEFT);
      context.drawText(
          card.footerRight(),
          UiRect.of(
              rect.x() + rect.width() * 0.50f,
              rect.bottom() - 25f,
              rect.width() * 0.46f - 12f,
              17f),
          "default10",
          colors.readableText(colors.mutedText(), cardSurface),
          1f,
          UiTextAlignment.RIGHT);
      AccountDashboardUiSupportV1.hairline(
          context, rect.x() + 12f, rect.bottom() - 32f, rect.right() - 12f, false);
    }
  }

  /** 底部分批执行时间线；右侧真实开口在可用时保留舷窗与窗框安全带。 */
  private static final class ExecutionPanel extends UiNode {
    private OrdersDashboardContentV1.ExecutionV1 execution;
    private AccountDashboardUiSupportV1.PreparedText title;
    private AccountDashboardUiSupportV1.PreparedText subtitle;
    private AccountDashboardUiSupportV1.PreparedText badge;
    private AccountDashboardUiSupportV1.PreparedText progress;
    private final List<AccountDashboardUiSupportV1.PreparedText> days =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
    private final List<AccountDashboardUiSupportV1.PreparedText> states =
        new ArrayList<AccountDashboardUiSupportV1.PreparedText>();
    private UiRect actualHole = UiRect.EMPTY;
    private UiRect contentRect = UiRect.EMPTY;

    ExecutionPanel(OrdersDashboardContentV1 owner) {
      super(UiStyle.of());
      setContent(owner.execution());
    }

    void updateContent(OrdersDashboardContentV1 owner) {
      setContent(owner.execution());
      invalidateLayout();
    }

    UiRect actualPortholeBounds() {
      return actualHole;
    }

    private void setContent(OrdersDashboardContentV1.ExecutionV1 next) {
      execution = next;
      if (execution == null) {
        title = AccountDashboardUiSupportV1.left("", "default15bold", 20);
        subtitle = AccountDashboardUiSupportV1.left("", "default11", 16);
        badge = AccountDashboardUiSupportV1.center("", "default10", 15);
        progress = AccountDashboardUiSupportV1.left("", "default10", 14);
        days.clear();
        states.clear();
        return;
      }
      title =
          AccountDashboardUiSupportV1.left(
              execution.title().isEmpty() ? " " : execution.title(), "default15bold", 20);
      subtitle =
          AccountDashboardUiSupportV1.left(
              execution.subtitle().isEmpty() ? " " : execution.subtitle(), "default11", 16);
      badge =
          AccountDashboardUiSupportV1.center(
              execution.limitBadge().isEmpty() ? " " : execution.limitBadge(), "default10", 15);
      progress =
          AccountDashboardUiSupportV1.left(
              execution.progressLabel().isEmpty() ? " " : execution.progressLabel(),
              "default10",
              14);
      days.clear();
      states.clear();
      for (OrdersDashboardContentV1.TimelinePointV1 point : execution.timeline()) {
        days.add(AccountDashboardUiSupportV1.left(point.dayLabel(), "default10bold", 14));
        states.add(AccountDashboardUiSupportV1.left(point.stateLabel(), "default10", 14));
      }
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 400, 136);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      float portholeW = Math.min(260f, assignedBounds.width() * 0.22f);
      float portholeH = assignedBounds.height() - 32f;
      actualHole = UiRect.EMPTY;
      if (portholeW >= TradingWorkstationPortholeV1.MIN_VISIBLE_WIDTH
          && portholeH >= TradingWorkstationPortholeV1.MIN_VISIBLE_HEIGHT) {
        actualHole =
            UiRect.of(
                assignedBounds.right() - 16f - portholeW,
                assignedBounds.y() + 16f,
                portholeW,
                portholeH);
      }
      float contentW =
          actualHole.isPositive()
              ? Math.max(220f, actualHole.x() - assignedBounds.x() - 14f)
              : assignedBounds.width();
      contentRect =
          UiRect.of(assignedBounds.x(), assignedBounds.y(), contentW, assignedBounds.height());
      title.layout(94, context);
      subtitle.layout(Math.max(100, Math.round(contentW - 220f)), context);
      badge.layout(116, context);
      progress.layout(130, context);
      int count = Math.max(1, days.size());
      float innerW = Math.max(1f, contentW - 36f);
      float step = innerW / count;
      for (int index = 0; index < days.size(); index++) {
        days.get(index).layout(Math.max(1, Math.round(step - 8f)), context);
        states.get(index).layout(Math.max(1, Math.round(step - 8f)), context);
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      UiTheme.Colors colors = context.theme().colors();
      UiRect panel =
          UiRect.hostBounds(bounds().x(), bounds().y(), bounds().width(), bounds().height());
      OrdersDashboardUiSupportV1.paintPanelWithArmorHole(
          context, panel, 12f, colors.surfaceAlternate(), 1f, actualHole);
      float titleWidth = Math.max(1f, title.measuredWidth() + 1f);
      title.draw(context, panel.x() + 16f, panel.y() + 10f, titleWidth, 22f, colors.text(), 1f);
      UiRect badgeRect =
          UiRect.of(
              panel.x() + Math.max(140f, contentRect.width() - 128f), panel.y() + 9f, 112f, 23f);
      float subtitleX = panel.x() + 16f + titleWidth + 10f;
      float subtitleWidth = Math.max(1f, badgeRect.x() - 8f - subtitleX);
      subtitle.draw(
          context, subtitleX, panel.y() + 13f, subtitleWidth, 18f, colors.mutedText(), 1f);
      AccountDashboardUiSupportV1.paintSoftChip(context, badgeRect, UiSemanticToneV1.ACCENT, 8f);
      badge.draw(
          context,
          badgeRect.x() + 4f,
          badgeRect.y() + 4f,
          badgeRect.width() - 8f,
          badgeRect.height() - 8f,
          colors.focus(),
          1f);

      int count = execution.timeline().size();
      float innerX = panel.x() + 18f;
      float innerW = Math.max(1f, contentRect.width() - 36f);
      if (count > 0) {
        UiRect timelineBand =
            UiRect.of(
                panel.x() + 12f, panel.y() + 45f, Math.max(1f, contentRect.width() - 24f), 56f);
        int timelineSurface =
            TradingWorkstationPaletteV1.mixRgb(colors.surfaceAlternate(), colors.surface(), 0.78f);
        // 时间轴底板属于执行信息容器：先把 78% 白色叠在面板本色上得到真实最终面层，
        // 再用共享装甲板锁定边界；进度线、刻度与节点仍在最上层独立绘制，颜色语义不被边框改变。
        UiRoundedGlassPaintV1.fillPanel(
            context, timelineBand, timelineSurface, 1f, 8f, colors.border(), 0.18f);
        float step = innerW / count;
        float timelineY = panel.y() + 66f;
        AccountDashboardUiSupportV1.paintTicks(
            context,
            innerX,
            timelineBand.y() + 8f,
            innerX + innerW,
            Math.max(2, count),
            timelineBand.height() - 16f,
            colors.border(),
            0.18f);
        context.fill(UiRect.of(innerX, timelineY - 1.5f, innerW, 3f), colors.border(), 0.38f);
        float completedTimeline = innerW * clamp(execution.progressFraction(), 0f, 1f);
        context.fill(
            UiRect.of(innerX, timelineY - 1.5f, Math.max(1f, completedTimeline), 3f),
            colors.focus(),
            0.82f);
        for (int index = 0; index < count; index++) {
          float cx = innerX + step * index;
          OrdersDashboardContentV1.TimelinePointV1 point = execution.timeline().get(index);
          int markerColor = point.tone().argb(colors);
          UiRoundedGlassPaintV1.fillCircle(context, cx, timelineY, 7f, markerColor, 0.15f);
          UiRoundedGlassPaintV1.fillCircle(context, cx, timelineY, 4.4f, markerColor, 1f);
          UiRoundedGlassPaintV1.fillCircle(context, cx, timelineY, 1.7f, colors.surface(), 0.78f);
          days.get(index)
              .draw(
                  context,
                  cx + 8f,
                  panel.y() + 52f,
                  Math.max(1f, step - 10f),
                  17f,
                  index == count - 1
                          && !point.tone().equals(OrdersDashboardContentV1.ToneV1.POSITIVE)
                      ? colors.focus()
                      : colors.mutedText(),
                  1f);
          states
              .get(index)
              .draw(
                  context,
                  cx + 8f,
                  panel.y() + 72f,
                  Math.max(1f, step - 10f),
                  17f,
                  colors.mutedText(),
                  1f);
        }
      }
      float barY = panel.bottom() - 26f;
      float barX = panel.x() + 16f;
      float barWidth = Math.max(1f, contentRect.width() - 32f);
      progress.draw(context, barX, barY - 20f, 130f, 17f, colors.mutedText(), 1f);
      UiRect executionProgress = UiRect.of(barX, barY, barWidth, 10f);
      AccountDashboardUiSupportV1.paintProgressTrack(
          context, executionProgress, execution.progressFraction(), colors.focus());
      AccountDashboardUiSupportV1.paintTicks(
          context,
          executionProgress.x() + 4f,
          barY - 2f,
          executionProgress.right() - 4f,
          16,
          14f,
          colors.border(),
          0.28f);
      float executionKnobX =
          executionProgress.x()
              + executionProgress.width() * clamp(execution.progressFraction(), 0f, 1f);
      UiRoundedGlassPaintV1.fillCircle(
          context, executionKnobX, barY + 5f, 5.2f, colors.surface(), 1f);
      UiRoundedGlassPaintV1.outlineCircle(
          context, executionKnobX, barY + 5f, 5.2f, colors.focus(), 0.92f, 1.3f);
    }
  }

  private static int paletteMix(int first, int second, float ratio) {
    return org.sectorbourse.ui.TradingWorkstationPaletteV1.mixRgb(first, second, ratio);
  }

  private static UiRect expand(UiRect rect, float amount) {
    if (rect == null || !rect.isPositive()) {
      return rect;
    }
    return UiRect.of(
        rect.x() - amount,
        rect.y() - amount,
        rect.width() + amount * 2f,
        rect.height() + amount * 2f);
  }

  private static float clamp(float value, float minimum, float maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }
}
