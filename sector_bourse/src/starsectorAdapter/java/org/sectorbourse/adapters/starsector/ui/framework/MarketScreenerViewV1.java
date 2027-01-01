/*
 * 职责：把行情筛选规格组合为“列表 / 板块热度”页签、工具动作、摘要、单一滚动正文和分页。
 * 输入/输出：不可变 MarketScreenerContentV1 输出版本化 retained 节点、真实表格/热力图和焦点顺序。
 * 不变量：正文只有一个 ScrollView；按钮按真实字体测量换行；每个动作/tile/行身份唯一且不重叠。
 * 边界：不读取运行时、不格式化业务数值、不执行交易；选择与翻页只调用内容规格注入的回调。
 * 失败语义：非正尺寸、重复动作 ID 或非法内容由构造期拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;
import org.sectorbourse.ui.WorkstationButtonRowLayoutV1;

/** 行情页运行时与 Java2D 预览共同消费的 retained 页面视图。 */
public final class MarketScreenerViewV1 extends UiContainer implements RetainedPageViewV1 {
  private static final int TAB_HEIGHT = 32;
  private static final int TAB_GAP = 4;
  private static final int TOOLBAR_SIDE_PADDING = 12;
  private static final int TOOLBAR_GAP = 4;
  private static final int TOOLBAR_BUTTON_HEIGHT = TradingWorkstationMetricsV1.CONTROL_HEIGHT;
  private static final int TOOLBAR_ROW_GAP = 4;
  private static final int PAGER_HEIGHT = 36;
  private static final int PAGER_BUTTON_WIDTH = 80;
  private static final int PAGER_BUTTON_HEIGHT = TradingWorkstationMetricsV1.CONTROL_HEIGHT;
  private static final int PAGER_SIDE_PADDING = 12;
  private static final int PAGER_STATUS_GAP = 8;

  /** 与 ScrollView 的 padding 一致，用于把正文总高度还原成真实内容底部。 */
  private static final int BODY_PADDING = 4;

  // 摘要卡可换成中英多行，另含滚动内边距、分节标题与表头；预留不足会让最后一整行被视口底边裁掉。
  private static final int PAGE_SUMMARY_RESERVE = 168;

  private final int width;
  private final int height;
  private final Tabs tabs;
  private final List<Button> toolbarButtons;
  private final List<UiRect> toolbarRowRects = new ArrayList<UiRect>();
  private UiRect toolbarBandRect = UiRect.EMPTY;
  private UiRect scrollFrameRect = UiRect.EMPTY;
  private UiRect footerBandRect = UiRect.EMPTY;

  /** 行业热力图下方由真实内容测量得到的渲染挖空开口；列表与公司热力图保持空矩形。 */
  private UiRect portholeBounds = UiRect.EMPTY;

  /** 布局期预扩出的窗框安全带与圆角，绘制热路径不再逐帧分配或重算。 */
  private UiRect portholeCutout = UiRect.EMPTY;

  private float portholeCutoutRadius;

  private final Map<String, Button> actions;
  private final Text summaryLead;
  private final Text summaryDetail;
  private final BreadthBarNode breadthBar;
  private final ScrollView scrollView;
  private Table table;
  private SectorHeatmapV1 heatmap;
  private final Button previousButton;
  private final Text pagerStatus;
  private final Button nextButton;
  private final MarketScreenerContentV1.PagerV1 pager;
  // 保存最近一次已安装内容只用于判断原地更新是否保持同一树结构；业务真相仍来自 Presenter。
  private MarketScreenerContentV1 content;

  /** 使用已格式化行情内容构建完整 retained 视图。 */
  public MarketScreenerViewV1(int width, int height, MarketScreenerContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("market screener view requires positive size");
    }
    MarketScreenerContentV1 checked = Objects.requireNonNull(content, "content");
    this.content = checked;
    this.width = width;
    this.height = height;
    this.pager = checked.pager();
    UiProductionDataChainV1.bindField(this, "market.screener.rows");
    UiProductionDataChainV1.bindField(this, "market.screener.total_count");
    UiProductionDataChainV1.bindField(this, "market.screener.visible_count");
    UiProductionDataChainV1.bindField(this, "market.screener.tiles");
    UiProductionDataChainV1.bindField(this, "market.screener.view");
    this.actions = new LinkedHashMap<String, Button>();
    UiTheme theme = UiTheme.defaults();
    tabs =
        new Tabs(
            UiStyle.of().height(TAB_HEIGHT).padding(4),
            checked.viewLabels(),
            UiTextStyle.singleLine("insignia15LTaa", 15)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 2)
                .ellipsize(false),
            theme.colors().focus(),
            theme.colors().mutedText(),
            checked.selectedView().ordinal(),
            checked.viewListener());
    UiProductionDataChainV1.bindControl(tabs, "@market-view-tab");
    toolbarButtons = new ArrayList<Button>();
    for (MarketScreenerContentV1.ActionV1 action : checked.toolbarActions()) {
      Button button = createActionButton(action);
      UiProductionDataChainV1.bindControl(button, action.id());
      toolbarButtons.add(button);
      if (actions.put(action.id(), button) != null) {
        throw new IllegalArgumentException("duplicate market action id: " + action.id());
      }
    }
    summaryLead =
        new Text(
            UiStyle.of().fillWidth(true),
            checked.summaryLead(),
            UiTextStyle.singleLine("insignia15LTaa", 18).wrap(true, 3).ellipsize(false),
            theme.colors().info(),
            1f);
    summaryDetail =
        new Text(
            UiStyle.of().fillWidth(true),
            checked.summaryDetail(),
            UiTextStyle.singleLine("default", 13).wrap(true, 6).ellipsize(false).lineGap(1),
            theme.colors().text(),
            1f);
    int breadthTotal =
        checked.breadthAdvancing() + checked.breadthDeclining() + checked.breadthUnchanged();
    breadthBar =
        breadthTotal > 0
            ? new BreadthBarNode(
                checked.breadthAdvancing(), checked.breadthDeclining(), checked.breadthUnchanged())
            : null;
    Column body = new Column(UiStyle.of().fillWidth(true).padding(12).gap(8));
    if (!checked.summaryLead().isEmpty() || !checked.summaryDetail().isEmpty()) {
      // 摘要是一块完整白色圆角卡，左侧压入一条满色焦点胶囊；少量铺满颜色，
      // 其余保持冷白，避免整页每条信息都被装进独立盒子。
      Column summaryContent = new Column(UiStyle.of().fillWidth(true).padding(12).gap(2));
      if (!checked.summaryLead().isEmpty()) {
        summaryContent.addChild(summaryLead);
      }
      if (!checked.summaryDetail().isEmpty()) {
        summaryContent.addChild(summaryDetail);
      }
      if (breadthBar != null) {
        summaryContent.addChild(breadthBar);
      }
      SummaryBackdropV1 summaryBackdrop = new SummaryBackdropV1();
      body.addChild(new Stack(UiStyle.of().fillWidth(true), summaryBackdrop, summaryContent));
    }
    // 热力图模式下排行已改为按需浮层，主视图不再创建一棵永远不挂载的 Company/Sector 排行表，
    // 避免几百家公司时同时保留两张行模型与隐藏布局对象。列表模式仍只创建这一张真实表。
    table =
        checked.selectedView() == MarketScreenerContentV1.ViewV1.LIST
            ? createTable(checked, checked.rowListener())
            : null;
    heatmap = createHeatmap(checked);
    if (checked.selectedView() == MarketScreenerContentV1.ViewV1.LIST) {
      if (table != null) {
        addSectionTitle(body, checked.listTitle());
        body.addChild(table);
      } else if (!checked.emptyMessage().isEmpty()) {
        body.addChild(emptyText(checked.emptyMessage()));
      }
    } else {
      if (heatmap != null && heatmap.tileCount() > 0) {
        addSectionTitle(body, checked.heatmapTitle());
        body.addChild(heatmap);
      } else if (!checked.emptyMessage().isEmpty()) {
        body.addChild(emptyText(checked.emptyMessage()));
      }
    }
    if (!checked.footnote().isEmpty()) {
      body.addChild(
          new Text(
              UiStyle.of().fillWidth(true),
              checked.footnote(),
              UiTextStyle.singleLine("default", 13).wrap(true, 8).ellipsize(false).lineGap(1),
              theme.colors().mutedText(),
              1f));
    }
    // 摘要、热力图和下方排行属于同一个纵向 ScrollView；排行不是粘性底栏，会跟随全部色块一起滚动。
    scrollView = new ScrollView(UiStyle.of().fillWidth(true).padding(BODY_PADDING), body);
    addChild(tabs);
    for (Button button : toolbarButtons) {
      addChild(button);
    }
    addChild(scrollView);
    if (pager == null) {
      previousButton = null;
      pagerStatus = null;
      nextButton = null;
    } else {
      previousButton =
          new Button(
              UiStyle.fixed(PAGER_BUTTON_WIDTH, PAGER_BUTTON_HEIGHT),
              pager.previousLabel(),
              UiTextStyle.singleLine("insignia15LTaa", 14)
                  .alignment(UiTextAlignment.CENTER)
                  .wrap(true, 1)
                  .ellipsize(false),
              theme.colors().focus(),
              ignored -> {
                pager.previousAction().run();
                return true;
              });
      previousButton.setEnabled(pager.previousEnabled());
      UiProductionDataChainV1.bindControl(previousButton, "@market-screener-previous");
      pagerStatus =
          new Text(
              UiStyle.of().fillWidth(true),
              pager.status(),
              UiTextStyle.singleLine("insignia15LTaa", 14).alignment(UiTextAlignment.CENTER),
              theme.colors().mutedText(),
              1f);
      nextButton =
          new Button(
              UiStyle.fixed(PAGER_BUTTON_WIDTH, PAGER_BUTTON_HEIGHT),
              pager.nextLabel(),
              UiTextStyle.singleLine("insignia15LTaa", 14)
                  .alignment(UiTextAlignment.CENTER)
                  .wrap(true, 1)
                  .ellipsize(false),
              theme.colors().text(),
              ignored -> {
                pager.nextAction().run();
                return true;
              });
      nextButton.setEnabled(pager.nextEnabled());
      UiProductionDataChainV1.bindControl(nextButton, "@market-screener-next");
      addChild(previousButton);
      addChild(pagerStatus);
      addChild(nextButton);
    }
  }

  /**
   * 在同一视图模式下原地更新行情数据、树图 tile、排行行与分页状态。
   *
   * <p>快照刷新不改变页签、工具栏动作身份、列定义、正文块结构或分页器有无时，复用现有 `Tabs`、`Button`、`Table`、`ScrollView` 与
   * `SectorHeatmapV1` 实例，避免每个市场 tick 重建整棵 retained 树和重新挂接焦点/数据链观察器。结构变化返回 {@code false}，由宿主重建；
   * 此方法在返回前完成候选行校验，不留下半更新节点。
   */
  public boolean updateContent(MarketScreenerContentV1 next) {
    MarketScreenerContentV1 checked = Objects.requireNonNull(next, "next");
    if (!sameStructure(content, checked)) {
      return false;
    }
    if (table != null) {
      // 只有列表模式持有真实 Table；热力图模式不再为了隐藏排行表把几百行每 tick 转成 Table.Row。
      // 行转换仍先完整构造再替换，单项异常不会留下半更新表。
      List<Table.Row> replacementRows = tableRows(checked);
      table.setRows(replacementRows);
      if (!checked.selectedRowId().isEmpty()) {
        table.selectRowId(checked.selectedRowId());
      }
    }
    if (heatmap != null) {
      heatmap.updateTiles(checked.heatTiles());
    }
    summaryLead.setText(checked.summaryLead());
    summaryDetail.setText(checked.summaryDetail());
    if (breadthBar != null) {
      breadthBar.setCounts(
          checked.breadthAdvancing(), checked.breadthDeclining(), checked.breadthUnchanged());
    }
    for (int index = 0; index < toolbarButtons.size(); index++) {
      MarketScreenerContentV1.ActionV1 action = checked.toolbarActions().get(index);
      Button button = toolbarButtons.get(index);
      button.setLabel(action.label());
      button.setEnabled(action.enabled());
      button.setSelected(action.selected());
    }
    if (pager != null) {
      MarketScreenerContentV1.PagerV1 nextPager = checked.pager();
      previousButton.setLabel(nextPager.previousLabel());
      previousButton.setEnabled(nextPager.previousEnabled());
      pagerStatus.setText(nextPager.status());
      nextButton.setLabel(nextPager.nextLabel());
      nextButton.setEnabled(nextPager.nextEnabled());
    }
    tabs.selectSilently(checked.selectedView().ordinal());
    content = checked;
    invalidateLayout();
    return true;
  }

  /** 列表页每页可完整显示的固定高度行数。 */
  public static int listPageCapacity(int viewportHeight) {
    int available =
        Math.max(
            1,
            viewportHeight
                - TAB_HEIGHT
                - TAB_GAP
                - TOOLBAR_BUTTON_HEIGHT
                - TOOLBAR_GAP
                - PAGER_HEIGHT
                - PAGE_SUMMARY_RESERVE);
    return Math.max(5, Math.min(24, available / TradingWorkstationMetricsV1.TABLE_ROW_HEIGHT));
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the tab strip and the UI root intentionally registers it.")
  public Tabs tabs() {
    return tabs;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The view owns the scroll viewport and the root registers it as a focus target.")
  public ScrollView scrollView() {
    return scrollView;
  }

  /**
   * 返回行业热力图下方由真实正文高度推导出的舷窗开口。
   *
   * <p>开口只在该页展示行业热力图且正文未填满滚动视口时存在；切换到公司热力图或列表后， 正文高度与模式条件立即使其变为空矩形，宿主不会残留旧舷窗或误挖空新页面。
   */
  @Override
  public UiRect portholeBounds() {
    return portholeBounds;
  }

  public List<Button> toolbarButtons() {
    return Collections.unmodifiableList(new ArrayList<Button>(toolbarButtons));
  }

  @Override
  public void paint(UiRenderContext context) {
    if (bounds().isPositive()) {
      UiTheme.Colors colors = context.theme().colors();
      // 外层先铺一整块不透明的白色工作面，阻止父级面板的流光从文字和色块间透成零散竖线；
      // 内缩 2px 保留父面板真实边框，圆角同时跟随主题深浅模式。
      UiRect surface =
          UiRect.of(
              bounds().x() + 2f,
              bounds().y() + 2f,
              Math.max(1f, bounds().width() - 4f),
              Math.max(1f, bounds().height() - 4f));
      float surfaceRadius = Math.max(0f, UiRoundedGlassPaintV1.panelRadius(context) - 2f);
      if (portholeCutout.isPositive()) {
        // 外层面板先在真实开口及窗框安全带处挖空；否则 ScrollView 的透明区域仍会被白色底板盖住。
        UiRoundedGlassPaintV1.fillPanelWithRoundedHole(
            context,
            surface,
            colors.surface(),
            1f,
            surfaceRadius,
            portholeCutout,
            portholeCutoutRadius);
      } else {
        UiRoundedGlassPaintV1.fillPanel(context, surface, colors.surface(), 1f, surfaceRadius);
      }
      // 中间面板按“工具带 / 正文视口 / 分页带”三层铺底：外层仍是工作台白色面板，
      // 轻冷色内衬提供清晰分隔，避免页签、摘要、热力图和分页挤成同一张白纸。
      if (toolbarBandRect.isPositive()) {
        paintBand(context, toolbarBandRect, colors, colors.surfaceAlternate(), 0.80f, 0.44f, 14f);
      }
      if (scrollFrameRect.isPositive()) {
        // 正文带本身也是不透明面板；只有它与外层同时挖空，底层 Campaign 星图才能从剩余区域透出。
        paintBand(
            context,
            scrollFrameRect,
            colors,
            colors.surface(),
            1f,
            0.38f,
            14f,
            portholeCutout,
            portholeCutoutRadius);
      }
      if (footerBandRect.isPositive()) {
        paintBand(context, footerBandRect, colors, colors.surfaceAlternate(), 0.58f, 0.34f, 12f);
      }
    }
    for (UiRect row : toolbarRowRects) {
      if (row.isPositive()) {
        UiRoundedGlassPaintV1.groove(
            context, row, Math.max(1f, UiRoundedGlassPaintV1.controlRadius(context)));
      }
    }
    super.paint(context);
  }

  /**
   * 绘制行情内部功能区衬底。
   *
   * <p>轮廓只用于表达工具带、正文与页脚之间的层级，不改变任何子节点边界或命中矩形； 填充必须先于子节点，确保按钮、表格和热力块仍绘制在最上层。
   */
  private static void paintBand(
      UiRenderContext context,
      UiRect rect,
      UiTheme.Colors colors,
      int fillArgb,
      float fillOpacity,
      float outlineOpacity,
      float radius) {
    paintBand(
        context, rect, colors, fillArgb, fillOpacity, outlineOpacity, radius, UiRect.EMPTY, 0f);
  }

  /**
   * 绘制可挖空内部带的变体，确保市场热力图舷窗不会被二层滚动底板遮住。
   *
   * <p>三层环带仍由共享 {@link UiRoundedGlassPaintV1#fillPanelWithRoundedHole} 生成；工具栏和页脚没有
   * 开口时继续走无孔版本，避免为不相关区域多做一次空矩形判断之外的工作。
   */
  private static void paintBand(
      UiRenderContext context,
      UiRect rect,
      UiTheme.Colors colors,
      int fillArgb,
      float fillOpacity,
      float outlineOpacity,
      float radius,
      UiRect cutout,
      float cutoutRadius) {
    // 工具带、正文视口和页脚带是行情页内部的三块独立区域；先按原来的透明度把色面与
    // 白色工作面预合成，再用同一不透明面层绘制三层实体边。这样版式层级不再依赖
    // 顶部那根 1px 高光或外圈细描边，滚动重绘也少一次额外矩形提交。
    int composited = TradingWorkstationPaletteV1.mixRgb(colors.surface(), fillArgb, fillOpacity);
    if (cutout != null && cutout.isPositive()) {
      UiRoundedGlassPaintV1.fillPanelWithRoundedHole(
          context, rect, composited, 1f, radius, cutout, cutoutRadius);
    } else {
      UiRoundedGlassPaintV1.fillPanel(
          context, rect, composited, 1f, radius, colors.border(), outlineOpacity);
    }
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The returned table is a retained child owned by this view.")
  public Table table() {
    return table;
  }

  /**
   * 返回当前已安装的不可变行情内容。
   *
   * <p>排行浮层只读取这一份列定义、行集合和选中状态，不再从 Presenter 重新格式化第二套列表； 视图原地刷新后该引用也会替换为最新快照内容。
   */
  public MarketScreenerContentV1 content() {
    return content;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The returned heatmap is a retained child owned by this view.")
  public SectorHeatmapV1 heatmap() {
    return heatmap;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the action button and callers inspect retained state.")
  public Button action(String id) {
    Button button = actions.get(id);
    if (button == null) {
      throw new IllegalArgumentException("unknown market action: " + id);
    }
    return button;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the pager button and callers inspect retained state.")
  public Button previousButton() {
    return previousButton;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the pager button and callers inspect retained state.")
  public Button nextButton() {
    return nextButton;
  }

  public List<UiNode> focusTargets() {
    List<UiNode> result = new ArrayList<UiNode>();
    result.add(tabs);
    result.addAll(toolbarButtons);
    result.add(scrollView);
    if (heatmap != null && heatmap.tileCount() > 0) {
      result.add(heatmap);
    }
    if (previousButton != null) {
      result.add(previousButton);
      result.add(nextButton);
    }
    return Collections.unmodifiableList(result);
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
    UiLayoutPass.layoutChild(tabs, UiRect.of(0, 0, viewWidth, TAB_HEIGHT), context);
    int cursorY = TAB_HEIGHT + TAB_GAP;
    cursorY = layoutToolbar(viewWidth, cursorY, context);
    toolbarBandRect =
        cursorY > 4
            ? UiRect.of(6f, 0f, Math.max(1f, viewWidth - 12f), Math.max(1f, cursorY))
            : UiRect.EMPTY;
    int footerHeight = pager == null ? 0 : PAGER_HEIGHT;
    int scrollHeight = Math.max(0, viewHeight - cursorY - footerHeight);
    scrollFrameRect =
        scrollHeight > 0
            ? UiRect.of(6f, cursorY, Math.max(1f, viewWidth - 12f), scrollHeight)
            : UiRect.EMPTY;
    if (scrollHeight <= 0) {
      UiLayoutPass.layoutChild(scrollView, UiRect.EMPTY, context);
    } else {
      UiLayoutPass.layoutChild(scrollView, UiRect.of(0, cursorY, viewWidth, scrollHeight), context);
    }
    portholeBounds = resolvePortholeBounds();
    updatePortholeCutout();
    if (pager == null) {
      return;
    }
    int pagerY = Math.max(cursorY, viewHeight - PAGER_BUTTON_HEIGHT - 8);
    int previousX = PAGER_SIDE_PADDING;
    int nextX =
        Math.max(
            previousX + PAGER_BUTTON_WIDTH + PAGER_STATUS_GAP,
            viewWidth - PAGER_SIDE_PADDING - PAGER_BUTTON_WIDTH);
    UiLayoutPass.layoutChild(
        previousButton,
        UiRect.of(previousX, pagerY, PAGER_BUTTON_WIDTH, PAGER_BUTTON_HEIGHT),
        context);
    int statusX = previousX + PAGER_BUTTON_WIDTH + PAGER_STATUS_GAP;
    int statusWidth = Math.max(1, nextX - PAGER_STATUS_GAP - statusX);
    UiLayoutPass.layoutChild(
        pagerStatus, UiRect.of(statusX, pagerY, statusWidth, PAGER_BUTTON_HEIGHT), context);
    UiLayoutPass.layoutChild(
        nextButton, UiRect.of(nextX, pagerY, PAGER_BUTTON_WIDTH, PAGER_BUTTON_HEIGHT), context);
    footerBandRect =
        UiRect.of(6f, Math.max(0f, pagerY - 4f), Math.max(1f, viewWidth - 12f), PAGER_HEIGHT + 2f);
  }

  /**
   * 从真实布局后的 ScrollView 正文高度推导行业热力图下的舷窗。
   *
   * <p>这里只允许行业热力图使用：公司热力图通常包含几十到数百个色块，应先保证全部公司可达，不因固定留窗挤压数据；列表页则由分页与表格占满。
   * 与侧栏内嵌小窗不同，行业热力图下方的空白是主画面的主要构成，因此不套用 {@code MAX_INLINE_WIDTH} / {@code MAX_INLINE_HEIGHT}
   * 上限，而是吃满共享安全边距以内的全部剩余区域；正文增多时可用高度自然缩小，低于共享最小可见尺寸即整体隐藏。
   */
  private UiRect resolvePortholeBounds() {
    if (content.selectedView() != MarketScreenerContentV1.ViewV1.HEATMAP
        || heatmap == null
        || heatmap.tileCount() <= 0) {
      return UiRect.EMPTY;
    }
    // 内容枚举不区分行业与公司热力图，因此以真实正文高度作为唯一让位条件：
    // 行业色块稀少时留窗；公司色块增多、填满视口后共享几何自动返回 null。
    UiRect viewport = scrollView.contentViewport();
    if (!viewport.isPositive()) {
      return UiRect.EMPTY;
    }
    float measuredContentBottom =
        viewport.y() + Math.max(0f, scrollView.contentHeight() - BODY_PADDING * 2f);
    float left = viewport.x() + TradingWorkstationPortholeV1.SIDE_MARGIN;
    float right = viewport.right() - TradingWorkstationPortholeV1.SIDE_MARGIN;
    float top = measuredContentBottom + TradingWorkstationPortholeV1.CONTENT_GAP;
    float bottom = viewport.bottom() - TradingWorkstationPortholeV1.BOTTOM_MARGIN;
    float width = right - left;
    float height = bottom - top;
    if (width < TradingWorkstationPortholeV1.MIN_VISIBLE_WIDTH
        || height < TradingWorkstationPortholeV1.MIN_VISIBLE_HEIGHT) {
      return UiRect.EMPTY;
    }
    return UiRect.of(left, top, width, height);
  }

  /**
   * 将真实开口按金属框外沿安全宽度向外扩，保证面板挖空先于宿主舷窗框，不留下白底压框。
   *
   * <p>结果在布局期缓存到字段，滚动或重绘热力图时不重复创建矩形、计算圆角或读取共享常量。
   */
  private void updatePortholeCutout() {
    if (!portholeBounds.isPositive()) {
      portholeCutout = UiRect.EMPTY;
      portholeCutoutRadius = 0f;
      return;
    }
    float clearance = TradingWorkstationPortholeV1.FRAME_OUTER_OFFSET + 0.5f;
    portholeCutout =
        UiRect.of(
            portholeBounds.x() - clearance,
            portholeBounds.y() - clearance,
            portholeBounds.width() + clearance * 2f,
            portholeBounds.height() + clearance * 2f);
    // 挖空与宿主窗框共用半径，随实际开口短边缩放，不把大小窗强拉成同一弧段。
    portholeCutoutRadius =
        TradingWorkstationPortholeV1.openingRadius(portholeBounds.width(), portholeBounds.height())
            + TradingWorkstationPortholeV1.FRAME_OUTER_OFFSET
            + 0.5f;
  }

  private int layoutToolbar(int viewWidth, int startY, UiTextMeasureContext context) {
    toolbarRowRects.clear();
    if (toolbarButtons.isEmpty()) {
      return startY;
    }
    int available = Math.max(1, viewWidth - TOOLBAR_SIDE_PADDING * 2);
    List<Float> preferred = new ArrayList<Float>(toolbarButtons.size());
    for (Button button : toolbarButtons) {
      MeasureResult measured =
          button.measure(
              MeasureSpec.unspecified(), MeasureSpec.exactly(TOOLBAR_BUTTON_HEIGHT), context);
      preferred.add(Float.valueOf(Math.min(available, Math.max(48, measured.width()))));
    }
    int y = startY;
    int index = 0;
    while (index < toolbarButtons.size()) {
      List<Integer> rowIndices = new ArrayList<Integer>();
      List<Float> rowWidths = new ArrayList<Float>();
      float used = 0f;
      while (index < toolbarButtons.size()) {
        float nextWidth = preferred.get(index).floatValue();
        float required = used + (rowIndices.isEmpty() ? 0f : TOOLBAR_GAP) + nextWidth;
        if (!rowIndices.isEmpty() && required > available) {
          break;
        }
        rowIndices.add(Integer.valueOf(index));
        rowWidths.add(Float.valueOf(nextWidth));
        used = required;
        index++;
      }
      float[] widths = toFloatArray(rowWidths);
      WorkstationButtonRowLayoutV1.LayoutV1 row =
          WorkstationButtonRowLayoutV1.fit(
              TOOLBAR_SIDE_PADDING, available, TOOLBAR_GAP, widths, widths);
      for (int column = 0; column < rowIndices.size(); column++) {
        Button button = toolbarButtons.get(rowIndices.get(column).intValue());
        UiLayoutPass.layoutChild(
            button,
            UiRect.of(
                Math.round(row.position(column)),
                y,
                Math.max(1, Math.round(row.width(column))),
                TOOLBAR_BUTTON_HEIGHT),
            context);
      }
      int first = rowIndices.get(0).intValue();
      int last = rowIndices.get(rowIndices.size() - 1).intValue();
      float rowLeft = Math.max(0f, Math.round(row.position(0)) - 2f);
      float rowRight =
          Math.min(
              viewWidth,
              Math.round(row.position(rowIndices.size() - 1) + row.width(rowIndices.size() - 1))
                  + 2f);
      if (first <= last && rowRight > rowLeft) {
        toolbarRowRects.add(UiRect.of(rowLeft, y, rowRight - rowLeft, TOOLBAR_BUTTON_HEIGHT));
      }
      y += TOOLBAR_BUTTON_HEIGHT + TOOLBAR_ROW_GAP;
    }
    return y;
  }

  private Button createActionButton(MarketScreenerContentV1.ActionV1 action) {
    Button button =
        new Button(
            UiStyle.of().height(TOOLBAR_BUTTON_HEIGHT).padding(5),
            action.label(),
            UiTextStyle.singleLine("insignia15LTaa", 14)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 2)
                .ellipsize(false),
            UiTheme.defaults().colors().info(),
            UiTheme.defaults().colors().focus(),
            ignored -> {
              action.activation().run();
              return true;
            });
    button.setEnabled(action.enabled());
    button.setSelected(action.selected());
    button.setGrouped(true);
    return button;
  }

  /**
   * 使用行情内容构造共享滚动表格。
   *
   * <p>列表页与按需排行浮层共用同一份列宽、行高、语义着色和命中绑定；调用方只可替换 选择回调，用来在回传业务行之前先关闭当前浮层，避免第二套表格样式或两套行格式。
   */
  static Table createTable(
      MarketScreenerContentV1 content, Table.SelectionListener selectionListener) {
    if (content.columns().isEmpty() || content.rows().isEmpty()) {
      return null;
    }
    List<Table.Column> columns = new ArrayList<Table.Column>(content.columns().size());
    for (MarketScreenerContentV1.ColumnV1 column : content.columns()) {
      columns.add(
          new Table.Column(
              column.header(), column.weight(), column.minimumWidth(), column.alignment()));
    }
    List<Table.Row> rows = tableRows(content);
    Table created =
        new Table(
            UiStyle.of().fillWidth(true),
            columns,
            rows,
            UiTextStyle.singleLine("default", UiTheme.defaults().typography().tableLineHeight())
                .wrap(true, 4)
                .ellipsize(false)
                .lineGap(1),
            UiTheme.defaults().colors().mutedText(),
            UiTheme.defaults().colors().text(),
            TradingWorkstationMetricsV1.TABLE_ROW_HEIGHT,
            6,
            TradingWorkstationMetricsV1.TABLE_HEADER_HEIGHT,
            selectionListener);
    UiProductionDataChainV1.bindControl(created, "@market-screener-row-select");
    if (!content.selectedRowId().isEmpty()) {
      created.selectRowId(content.selectedRowId());
    }
    return created;
  }

  private static List<Table.Row> tableRows(MarketScreenerContentV1 content) {
    List<Table.Row> rows = new ArrayList<Table.Row>(content.rows().size());
    for (MarketScreenerContentV1.RowV1 row : content.rows()) {
      rows.add(
          new Table.Row(
              row.rowId(),
              row.cells(),
              row.tone().argb(),
              row.highlightColumnIndex(),
              row.highlightText(),
              row.highlightColorArgb()));
    }
    return rows;
  }

  /**
   * 判断新旧内容能否复用同一 retained 节点树；仅允许快照数据、文本和数值变化。
   *
   * <p>页签文案/模式、工具栏动作序列、列定义、正文块有无以及分页器存在性任一变化都必须由宿主 重建，因为现有节点不提供替换回调或改变子节点结构的路径。
   */
  private static boolean sameStructure(
      MarketScreenerContentV1 current, MarketScreenerContentV1 next) {
    if (current.selectedView() != next.selectedView()
        || !current.viewLabels().equals(next.viewLabels())
        || !sameActions(current.toolbarActions(), next.toolbarActions())
        || !sameColumns(current.columns(), next.columns())
        || (current.pager() == null) != (next.pager() == null)
        || !current.listTitle().equals(next.listTitle())
        || !current.heatmapTitle().equals(next.heatmapTitle())
        || !current.emptyMessage().equals(next.emptyMessage())
        || !current.footnote().equals(next.footnote())) {
      return false;
    }
    boolean currentSummaryVisible =
        !current.summaryLead().isEmpty() || !current.summaryDetail().isEmpty();
    boolean nextSummaryVisible = !next.summaryLead().isEmpty() || !next.summaryDetail().isEmpty();
    boolean currentBreadthVisible =
        current.breadthAdvancing() + current.breadthDeclining() + current.breadthUnchanged() > 0;
    boolean nextBreadthVisible =
        next.breadthAdvancing() + next.breadthDeclining() + next.breadthUnchanged() > 0;
    boolean currentTableVisible = !current.columns().isEmpty() && !current.rows().isEmpty();
    boolean nextTableVisible = !next.columns().isEmpty() && !next.rows().isEmpty();
    boolean currentHeatmapVisible =
        current.selectedView() == MarketScreenerContentV1.ViewV1.HEATMAP
            && !current.heatTiles().isEmpty();
    boolean nextHeatmapVisible =
        next.selectedView() == MarketScreenerContentV1.ViewV1.HEATMAP
            && !next.heatTiles().isEmpty();
    return currentSummaryVisible == nextSummaryVisible
        && currentBreadthVisible == nextBreadthVisible
        && currentTableVisible == nextTableVisible
        && currentHeatmapVisible == nextHeatmapVisible;
  }

  private static boolean sameActions(
      List<MarketScreenerContentV1.ActionV1> current, List<MarketScreenerContentV1.ActionV1> next) {
    if (current.size() != next.size()) {
      return false;
    }
    for (int index = 0; index < current.size(); index++) {
      if (!current.get(index).id().equals(next.get(index).id())) {
        return false;
      }
    }
    return true;
  }

  private static boolean sameColumns(
      List<MarketScreenerContentV1.ColumnV1> current, List<MarketScreenerContentV1.ColumnV1> next) {
    if (current.size() != next.size()) {
      return false;
    }
    for (int index = 0; index < current.size(); index++) {
      MarketScreenerContentV1.ColumnV1 left = current.get(index);
      MarketScreenerContentV1.ColumnV1 right = next.get(index);
      if (!left.header().equals(right.header())
          || Float.compare(left.weight(), right.weight()) != 0
          || left.minimumWidth() != right.minimumWidth()
          || left.alignment() != right.alignment()) {
        return false;
      }
    }
    return true;
  }

  private static SectorHeatmapV1 createHeatmap(MarketScreenerContentV1 content) {
    if (content.selectedView() != MarketScreenerContentV1.ViewV1.HEATMAP
        || content.heatTiles().isEmpty()) {
      return null;
    }
    SectorHeatmapV1 heatmap =
        new SectorHeatmapV1(
            UiStyle.of().fillWidth(true), content.heatTiles(), content.heatmapListener());
    UiProductionDataChainV1.bindControl(heatmap, "@market-screener-heat-select");
    return heatmap;
  }

  private static void addSectionTitle(Column body, String title) {
    if (title == null || title.isEmpty()) {
      return;
    }
    body.addChild(
        new Text(
            UiStyle.of().fillWidth(true),
            title,
            UiTextStyle.singleLine("insignia15LTaa", 18).wrap(true, 2).ellipsize(false),
            UiTheme.defaults().colors().mutedText(),
            1f));
  }

  private static Text emptyText(String value) {
    return new Text(
        UiStyle.of().fillWidth(true),
        value,
        UiTextStyle.singleLine("default", 14).wrap(true, 8).ellipsize(false).lineGap(1),
        UiTheme.defaults().colors().mutedText(),
        1f);
  }

  private static float[] toFloatArray(List<Float> values) {
    float[] result = new float[values.size()];
    for (int index = 0; index < result.length; index++) {
      result[index] = values.get(index).floatValue();
    }
    return result;
  }

  /** 行情摘要的圆角白卡与压边焦点胶囊；作为独立叶子绘制，不改变 ScrollView 数据流。 */
  private static final class SummaryBackdropV1 extends UiNode {
    private SummaryBackdropV1() {
      super(UiStyle.of().fillWidth(true).fillHeight(true));
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 0, 0);
    }

    @Override
    public void paint(UiRenderContext context) {
      UiRect bounds = bounds();
      if (bounds == null || !bounds.isPositive()) {
        return;
      }
      // 行情主面板用完整厚度带建立一级层级，不再额外贴左侧竖条或底部细线当装饰。
      UiRoundedGlassPaintV1.fillArmorLayered(
          context, bounds, context.theme().colors().surface(), 1f, 14f);
    }
  }

  /**
   * 摘要底部的市场广度比例条。
   *
   * <p>只消费已经由 Presenter 归一化的上涨/下跌/平盘家数；颜色取活动主题的 positive、muted 与 negative，所以 LunaLib
   * 交换涨跌色后条带顺序仍表达正确的市场方向。总数为 0 时该节点根本 不进入摘要树，不能以空条伪装成“全部平盘”。
   */
  private static final class BreadthBarNode extends UiNode {
    private int advancing;
    private int declining;
    private int unchanged;

    private BreadthBarNode(int advancing, int declining, int unchanged) {
      super(UiStyle.of().fillWidth(true));
      setCounts(advancing, declining, unchanged);
    }

    private void setCounts(int advancing, int declining, int unchanged) {
      if (advancing < 0 || declining < 0 || unchanged < 0) {
        throw new IllegalArgumentException("market breadth counts must be non-negative");
      }
      if (this.advancing == advancing
          && this.declining == declining
          && this.unchanged == unchanged) {
        return;
      }
      this.advancing = advancing;
      this.declining = declining;
      this.unchanged = unchanged;
      invalidate(bounds());
    }

    @Override
    public MeasureResult measure(
        MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
      return UiSizing.resolve(
          style(),
          widthSpec,
          heightSpec,
          widthSpec.mode() == MeasureSpec.Mode.EXACTLY ? widthSpec.size() : 1,
          7);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
    }

    @Override
    public void paint(UiRenderContext context) {
      UiRect bounds = bounds();
      int total = advancing + declining + unchanged;
      if (!bounds.isPositive() || total <= 0) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      UiRoundedGlassPaintV1.fillArmor(context, bounds, colors.rail(), 0.96f, 3.5f);
      UiRoundedGlassPaintV1.outlineArmor(context, bounds, colors.border(), 0.26f, 1f, 3.5f);
      int nonZero = (declining > 0 ? 1 : 0) + (unchanged > 0 ? 1 : 0) + (advancing > 0 ? 1 : 0);
      // 每个非零分段后统一留 2px 呼吸缝，可用宽度先扣除全部间隙，三段加总不会越过轨道右边。
      float usable = Math.max(1f, bounds.width() - nonZero * 2f);
      float cursor = bounds.x();
      cursor =
          paintSegment(
              context, cursor, bounds.y(), usable * declining / total, colors.negative(), 0.94f);
      cursor =
          paintSegment(
              context, cursor, bounds.y(), usable * unchanged / total, colors.mutedText(), 0.72f);
      paintSegment(
          context, cursor, bounds.y(), usable * advancing / total, colors.positive(), 0.94f);
    }

    private static float paintSegment(
        UiRenderContext context, float x, float y, float width, int color, float opacity) {
      if (width <= 0.01f) {
        return x;
      }
      float painted = Math.max(1.5f, width);
      UiRoundedGlassPaintV1.fillArmor(context, UiRect.of(x, y, painted, 7f), color, opacity, 3.5f);
      return x + painted + 2f;
    }
  }
}
