/*
 * 职责：把行情规格组合为左侧筛选轨、右侧单一正文、“列表 / 板块热度”页签、公司浮卡和分页。
 * 输入/输出：不可变 MarketScreenerContentV1 输出版本化 retained 节点、真实表格/热力图和焦点顺序。
 * 不变量：正文只有一个 ScrollView；行业热力图占满正方形，公司热力图吃满整块主区；工具栏只在筛选轨内排布；
 *         行业模式右侧剩余矩形才暴露舷窗，列表/公司模式不保留旧开口；公司浮卡只拦截自身矩形；身份唯一且不重叠。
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
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;

/** 行情页运行时与 Java2D 预览共同消费的 retained 页面视图。 */
public final class MarketScreenerViewV1 extends UiContainer implements RetainedPageViewV1 {
  private static final int TAB_HEIGHT = 32;
  private static final int TAB_GAP = 4;
  private static final int TOOLBAR_GAP = 4;
  private static final int TOOLBAR_BUTTON_HEIGHT = TradingWorkstationMetricsV1.CONTROL_HEIGHT;
  private static final int TOOLBAR_ROW_GAP = 4;
  private static final int RAIL_SIDE_PADDING = 8;
  private static final int RAIL_TOP_PADDING = 8;
  private static final int RAIL_MIN_WIDTH = 128;
  private static final int RAIL_MAX_WIDTH = 176;
  private static final int RAIL_PREFERRED_PERCENT = 19;
  private static final int RAIL_MAIN_GAP = 6;
  private static final int CONTENT_MARGIN = 6;
  private static final int CARD_INSET = 8;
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
  private UiRect filterRailRect = UiRect.EMPTY;
  private UiRect scrollFrameRect = UiRect.EMPTY;
  private UiRect footerBandRect = UiRect.EMPTY;
  private UiRect mainContentRect = UiRect.EMPTY;
  private UiRect companyCardRegionRect = UiRect.EMPTY;

  /** 行业热力图正方形右侧由真实布局计算出的渲染挖空开口；列表与公司热力图保持空矩形。 */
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
  private final FloatingCompanyCardV1 companyCard;
  private float companyCardNormalizedX;
  private float companyCardNormalizedY;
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
    boolean listView = checked.selectedView() == MarketScreenerContentV1.ViewV1.LIST;
    boolean heatmapView = checked.selectedView() == MarketScreenerContentV1.ViewV1.HEATMAP;
    boolean companyHeatmapViewport =
        heatmapView && checked.heatmapFitsViewport() && !checked.heatTiles().isEmpty();
    boolean industryHeatmapViewport =
        heatmapView && !checked.heatmapFitsViewport() && !checked.heatTiles().isEmpty();
    // 两种热力图都让 ScrollView 锁定到父级分配的真实视口：公司模式占满整块主区，
    // 行业模式占满左侧正方形，避免树图按名义行高撑出滚动条而挤占舷窗。
    boolean fitHeatmapViewport = companyHeatmapViewport || industryHeatmapViewport;
    // 热力图视图不保留标题或摘要卡，正文几乎贴齐右侧主区域；列表仍保留内边距让摘要和表头有呼吸空间。
    UiStyle bodyStyle =
        UiStyle.of().fillWidth(true).padding(listView ? 10 : 2).gap(listView ? 8 : 0);
    if (fitHeatmapViewport) {
      // 固定视口热力图没有摘要和标题占位，正文列吃满 ScrollView 分配的精确高度；
      // 唯一带权重的树图子节点再接管全部剩余区域，保证公司数量增加时仍停留在主区内。
      bodyStyle = bodyStyle.fillHeight(true);
    }
    Column body = new Column(bodyStyle);
    if (listView && (!checked.summaryLead().isEmpty() || !checked.summaryDetail().isEmpty())) {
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
    if (listView) {
      if (table != null) {
        addSectionTitle(body, checked.listTitle());
        body.addChild(table);
      } else if (!checked.emptyMessage().isEmpty()) {
        body.addChild(emptyText(checked.emptyMessage()));
      }
    } else {
      if (heatmap != null && heatmap.tileCount() > 0) {
        // 热力图视图只保留工具带和色块本体：蓝框内的公司数量、涨跌统计、
        // 观察周期摘要及重复标题不再占用作业面积，列表页仍保留摘要供扫描使用。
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
    // 列表沿用普通纵向滚动；公司热力图把全部公司压进整块主区，行业热力图把固定数量的行业
    // 压进左侧正方形，两者只改变视口尺寸约束，不裁剪 tile，也不改写由权重决定的面积顺序。
    scrollView =
        new ScrollView(
            UiStyle.of().fillWidth(true).padding(BODY_PADDING), body, fitHeatmapViewport);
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
    MarketScreenerContentV1.CompanyCardV1 cardSpec = checked.companyCard();
    if (cardSpec == null) {
      companyCard = null;
      companyCardNormalizedX = 0f;
      companyCardNormalizedY = 0f;
    } else {
      companyCardNormalizedX = cardSpec.normalizedX();
      companyCardNormalizedY = cardSpec.normalizedY();
      companyCard = new FloatingCompanyCardV1(cardSpec, this::moveCompanyCard);
      // 浮卡最后挂入，绘制和命中都位于热力图、筛选轨与分页器之上；
      // 它只消费自身矩形内的指针事件，矩形外的点击继续命中原有控件。
      addChild(companyCard);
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
    if (companyCard != null) {
      // 浮卡拖动位置由会话保存；同结构快照刷新只替换指标/按钮状态，不重置玩家已经拖到的位置。
      companyCard.updateContent(checked.companyCard(), this::moveCompanyCard);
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
    int available = Math.max(1, viewportHeight - PAGER_HEIGHT - PAGE_SUMMARY_RESERVE);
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
   * 返回行业热力图正方形右侧由真实布局推导出的舷窗开口。
   *
   * <p>开口只在行业热力图展示时为右侧剩余区域生成；切换到公司热力图或列表后立即变为空矩形， 宿主不会残留旧舷窗或误挖空新页面。坐标相对于本视图，由宿主统一平移到工作站局部空间。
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
      // 中间面板按“左侧筛选轨 / 右侧主内容 / 列表分页带”三层铺底：外层仍是工作台白色面板，
      // 筛选轨使用略深的轻冷色内衬，右侧热力图与表格保持高亮可读的工作面。
      if (filterRailRect.isPositive()) {
        paintBand(context, filterRailRect, colors, colors.surfaceAlternate(), 0.80f, 0.44f, 14f);
      }
      if (scrollFrameRect.isPositive()) {
        // 正文带本身也是不透明面板。行业模式的开口在正方形右侧，不与正文带相交时不能把外部
        // 洞传进圆角环带绘制，否则会生成无效的反向环；只有真实相交才同时挖空。
        UiRect frameCutout =
            portholeCutout.isPositive() && scrollFrameRect.intersects(portholeCutout)
                ? portholeCutout
                : UiRect.EMPTY;
        paintBand(
            context,
            scrollFrameRect,
            colors,
            colors.surface(),
            1f,
            0.38f,
            14f,
            frameCutout,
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

  /** 返回当前非模态公司浮卡；未选中或已关闭时为 null。 */
  FloatingCompanyCardV1 companyCard() {
    return companyCard;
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
    if (companyCard != null) {
      result.addAll(companyCard.focusTargets());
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
    int railWidth = filterRailWidth(viewWidth);
    int railX = CONTENT_MARGIN;
    int railY = CONTENT_MARGIN;
    filterRailRect =
        UiRect.of(railX, railY, railWidth, Math.max(1, viewHeight - CONTENT_MARGIN * 2));
    layoutFilterRail(railX, railY, railWidth, context);

    int mainX = railX + railWidth + RAIL_MAIN_GAP;
    int mainWidth = Math.max(1, viewWidth - mainX - CONTENT_MARGIN);
    int mainY = CONTENT_MARGIN;
    int mainHeight = Math.max(1, viewHeight - CONTENT_MARGIN * 2);
    mainContentRect = UiRect.of(mainX, mainY, mainWidth, mainHeight);
    int footerHeight = pager == null ? 0 : PAGER_HEIGHT;
    int scrollWidth = mainWidth;
    int scrollHeight = Math.max(0, mainHeight - footerHeight);
    if (industryHeatmapVisible()) {
      // 行业热力图始终占主内容区左侧的正方形：边长取当前可用宽、高的较小值，
      // 这样右侧剩余条带完整连续，可由共享舷窗几何一次挖通，不会出现 L 形开口。
      int squareSide = Math.max(1, Math.min(mainWidth, Math.max(1, mainHeight - footerHeight)));
      scrollWidth = squareSide;
      scrollHeight = squareSide;
    }
    scrollFrameRect =
        scrollHeight > 0 ? UiRect.of(mainX, mainY, scrollWidth, scrollHeight) : UiRect.EMPTY;
    if (scrollHeight <= 0) {
      UiLayoutPass.layoutChild(scrollView, UiRect.EMPTY, context);
    } else {
      UiLayoutPass.layoutChild(scrollView, scrollFrameRect, context);
    }
    portholeBounds = resolvePortholeBounds();
    updatePortholeCutout();
    if (pager == null) {
      footerBandRect = UiRect.EMPTY;
    } else {
      int pagerY =
          mainY + Math.max(0, scrollHeight) + Math.max(0, (PAGER_HEIGHT - PAGER_BUTTON_HEIGHT) / 2);
      int previousX = mainX + PAGER_SIDE_PADDING;
      int nextX =
          Math.max(
              previousX + PAGER_BUTTON_WIDTH + PAGER_STATUS_GAP,
              mainX + mainWidth - PAGER_SIDE_PADDING - PAGER_BUTTON_WIDTH);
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
          UiRect.of(
              mainX,
              Math.max(mainY, pagerY - 4f),
              mainWidth,
              Math.min(mainHeight, PAGER_HEIGHT + 2f));
    }
    layoutCompanyCard(context);
  }

  /** 当前数据是否应由“正方形行业热力图 + 右侧舷窗”布局承载。 */
  private boolean industryHeatmapVisible() {
    return content.selectedView() == MarketScreenerContentV1.ViewV1.HEATMAP
        && !content.heatmapFitsViewport()
        && heatmap != null
        && heatmap.tileCount() > 0;
  }

  /**
   * 从行业热力图正方形的真实右边界推导右侧舷窗。
   *
   * <p>只允许行业热力图使用：公司热力图吃满整块主区且必须保持完整矩形，列表页则由表格与分页占据。 正方形与舷窗共用 {@link
   * TradingWorkstationPortholeV1#remainingBeside} 的纯几何规则， 空间低于共享最小值时直接返回空矩形，由宿主隐藏旧窗框，绝不留下压扁窗条。
   */
  private UiRect resolvePortholeBounds() {
    if (!industryHeatmapVisible()
        || !mainContentRect.isPositive()
        || !scrollFrameRect.isPositive()) {
      return UiRect.EMPTY;
    }
    TradingWorkstationLayoutV1.Bounds remaining =
        TradingWorkstationPortholeV1.remainingBeside(
            mainContentRect.x(),
            mainContentRect.y(),
            mainContentRect.width(),
            mainContentRect.height(),
            scrollFrameRect.right());
    return remaining == null
        ? UiRect.EMPTY
        : UiRect.of(remaining.x(), remaining.y(), remaining.width(), remaining.height());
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

  private static int filterRailWidth(int viewWidth) {
    int preferred = Math.round(viewWidth * (RAIL_PREFERRED_PERCENT / 100f));
    int bounded = Math.max(RAIL_MIN_WIDTH, Math.min(RAIL_MAX_WIDTH, preferred));
    int availableCap = Math.max(64, viewWidth / 2);
    return Math.max(64, Math.min(bounded, availableCap));
  }

  /**
   * 在左侧筛选轨内排布视图页签与工具按钮。
   *
   * <p>短按钮按两列成对摆放，长文案按钮独占一行；用真实字体测量决定搭配，避免中文能并排、英文却被 挤成截断。每行只画一个凹槽底板，按钮自身仍是共享三层装甲控件。
   */
  private void layoutFilterRail(int railX, int railY, int railWidth, UiTextMeasureContext context) {
    toolbarRowRects.clear();
    int innerX = railX + RAIL_SIDE_PADDING;
    int innerY = railY + RAIL_TOP_PADDING;
    int innerWidth = Math.max(1, railWidth - RAIL_SIDE_PADDING * 2);
    UiLayoutPass.layoutChild(tabs, UiRect.of(innerX, innerY, innerWidth, TAB_HEIGHT), context);
    int y = innerY + TAB_HEIGHT + TAB_GAP;
    if (toolbarButtons.isEmpty()) {
      return;
    }
    int columnWidth = Math.max(1, (innerWidth - TOOLBAR_GAP) / 2);
    List<Integer> preferred = new ArrayList<Integer>(toolbarButtons.size());
    for (Button button : toolbarButtons) {
      MeasureResult measured =
          button.measure(
              MeasureSpec.unspecified(), MeasureSpec.exactly(TOOLBAR_BUTTON_HEIGHT), context);
      // 测量宽度已经是整数逻辑像素，只需保底 1px；转 double 再 ceil 只会让读者误以为存在小数。
      preferred.add(Integer.valueOf(Math.max(1, measured.width())));
    }
    int index = 0;
    while (index < toolbarButtons.size()) {
      boolean pair =
          preferred.get(index).intValue() <= columnWidth
              && index + 1 < toolbarButtons.size()
              && preferred.get(index + 1).intValue() <= columnWidth;
      if (pair) {
        UiLayoutPass.layoutChild(
            toolbarButtons.get(index),
            UiRect.of(innerX, y, columnWidth, TOOLBAR_BUTTON_HEIGHT),
            context);
        UiLayoutPass.layoutChild(
            toolbarButtons.get(index + 1),
            UiRect.of(innerX + columnWidth + TOOLBAR_GAP, y, columnWidth, TOOLBAR_BUTTON_HEIGHT),
            context);
        index += 2;
      } else {
        UiLayoutPass.layoutChild(
            toolbarButtons.get(index),
            UiRect.of(innerX, y, innerWidth, TOOLBAR_BUTTON_HEIGHT),
            context);
        index++;
      }
      toolbarRowRects.add(
          UiRect.of(innerX - 2f, y - 2f, innerWidth + 4f, TOOLBAR_BUTTON_HEIGHT + 4f));
      y += TOOLBAR_BUTTON_HEIGHT + TOOLBAR_ROW_GAP;
    }
  }

  /**
   * 把公司浮卡放到主内容区内的归一化位置。
   *
   * <p>区域始终排除左侧筛选轨，因此拖动不会把卡片压到筛选按钮上；尺寸和坐标都按当前窗口夹紧， 所有公司参数都由不可变浮卡承载，不在这里重建业务文本。
   */
  private void layoutCompanyCard(UiTextMeasureContext context) {
    if (companyCard == null || !mainContentRect.isPositive()) {
      companyCardRegionRect = UiRect.EMPTY;
      return;
    }
    companyCardRegionRect =
        UiRect.of(
            mainContentRect.x() + CARD_INSET,
            mainContentRect.y() + CARD_INSET,
            Math.max(1f, mainContentRect.width() - CARD_INSET * 2f),
            Math.max(1f, mainContentRect.height() - CARD_INSET * 2f));
    int cardWidth =
        Math.min(
            FloatingCompanyCardV1.PREFERRED_WIDTH,
            Math.max(1, Math.round(companyCardRegionRect.width())));
    int cardHeight =
        Math.min(
            companyCard.preferredHeight(), Math.max(1, Math.round(companyCardRegionRect.height())));
    float maxX = Math.max(0f, companyCardRegionRect.width() - cardWidth);
    float maxY = Math.max(0f, companyCardRegionRect.height() - cardHeight);
    int x = Math.round(companyCardRegionRect.x() + companyCardNormalizedX * maxX);
    int y = Math.round(companyCardRegionRect.y() + companyCardNormalizedY * maxY);
    UiLayoutPass.layoutChild(companyCard, UiRect.of(x, y, cardWidth, cardHeight), context);
  }

  /** 拖动中的坐标先由父视图按当前主内容区夹紧，再写回归一化位置和宿主会话。 */
  private void moveCompanyCard(float desiredX, float desiredY) {
    if (companyCard == null || !companyCardRegionRect.isPositive()) {
      return;
    }
    float cardWidth =
        Math.min(
            FloatingCompanyCardV1.PREFERRED_WIDTH, Math.max(1f, companyCardRegionRect.width()));
    float cardHeight =
        Math.min(companyCard.preferredHeight(), Math.max(1f, companyCardRegionRect.height()));
    float maxX = Math.max(0f, companyCardRegionRect.width() - cardWidth);
    float maxY = Math.max(0f, companyCardRegionRect.height() - cardHeight);
    float clampedX = clamp(desiredX - companyCardRegionRect.x(), 0f, maxX);
    float clampedY = clamp(desiredY - companyCardRegionRect.y(), 0f, maxY);
    companyCardNormalizedX = maxX <= 0.01f ? 0f : clampedX / maxX;
    companyCardNormalizedY = maxY <= 0.01f ? 0f : clampedY / maxY;
    if (content.companyCard() != null) {
      content
          .companyCard()
          .positionListener()
          .moved(companyCardNormalizedX, companyCardNormalizedY);
    }
    // 拖动只手改卡片几何，不重建 Column、热力图或滚动内容；根层重新布局后按新位置分配卡片矩形。
    invalidateLayout();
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
        || current.heatmapFitsViewport() != next.heatmapFitsViewport()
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
    MarketScreenerContentV1.CompanyCardV1 currentCard = current.companyCard();
    MarketScreenerContentV1.CompanyCardV1 nextCard = next.companyCard();
    if ((currentCard == null) != (nextCard == null)) {
      return false;
    }
    if (currentCard != null
        && (!currentCard.instrumentId().equals(nextCard.instrumentId())
            || currentCard.metrics().size() != nextCard.metrics().size())) {
      return false;
    }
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
    // 在 Column 主轴上抢占剩余高度；ScrollView 的固定视口模式同时给了精确高度，
    // 因而公司整块主区与行业正方形都会按当前视口重排，而不是按名义 TILE_HEIGHT 生成超长内容。
    UiStyle heatmapStyle = UiStyle.of().fillWidth(true).fillHeight(true).withWeight(1f);
    SectorHeatmapV1 heatmap =
        new SectorHeatmapV1(heatmapStyle, content.heatTiles(), content.heatmapListener());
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

  private static float clamp(float value, float minimum, float maximum) {
    return Math.max(minimum, Math.min(maximum, value));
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
