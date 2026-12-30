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
import org.sectorbourse.ui.WorkstationButtonRowLayoutV1;

/** 行情页运行时与 Java2D 预览共同消费的 retained 页面视图。 */
public final class MarketScreenerViewV1 extends UiContainer {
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
  // 摘要卡可换成中英多行，另含滚动内边距、分节标题与表头；预留不足会让最后一整行被视口底边裁掉。
  private static final int PAGE_SUMMARY_RESERVE = 168;

  private final int width;
  private final int height;
  private final Tabs tabs;
  private final List<Button> toolbarButtons;
  private final List<UiRect> toolbarRowRects = new ArrayList<UiRect>();
  private final Map<String, Button> actions;
  private final Text summaryLead;
  private final Text summaryDetail;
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
      SummaryBackdropV1 summaryBackdrop = new SummaryBackdropV1();
      body.addChild(new Stack(UiStyle.of().fillWidth(true), summaryBackdrop, summaryContent));
    }
    table = createTable(checked);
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
      if (table != null) {
        addSectionTitle(body, checked.listTitle());
        body.addChild(table);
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
    scrollView = new ScrollView(UiStyle.of().fillWidth(true).padding(4), body);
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
    // 行转换会校验单元格数量；先构造完整候选行，再替换到已有 Table，避免后续步骤失败时半更新。
    List<Table.Row> replacementRows = tableRows(checked);
    if (table != null) {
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

  public List<Button> toolbarButtons() {
    return Collections.unmodifiableList(new ArrayList<Button>(toolbarButtons));
  }

  @Override
  public void paint(UiRenderContext context) {
    for (UiRect row : toolbarRowRects) {
      if (row.isPositive()) {
        UiRoundedGlassPaintV1.groove(
            context, row, Math.max(1f, UiRoundedGlassPaintV1.controlRadius(context)));
      }
    }
    super.paint(context);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The returned table is a retained child owned by this view.")
  public Table table() {
    return table;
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
    int footerHeight = pager == null ? 0 : PAGER_HEIGHT;
    int scrollHeight = Math.max(0, viewHeight - cursorY - footerHeight);
    if (scrollHeight <= 0) {
      UiLayoutPass.layoutChild(scrollView, UiRect.EMPTY, context);
    } else {
      UiLayoutPass.layoutChild(scrollView, UiRect.of(0, cursorY, viewWidth, scrollHeight), context);
    }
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

  private static Table createTable(MarketScreenerContentV1 content) {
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
            content.rowListener());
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
    boolean currentTableVisible = !current.columns().isEmpty() && !current.rows().isEmpty();
    boolean nextTableVisible = !next.columns().isEmpty() && !next.rows().isEmpty();
    boolean currentHeatmapVisible =
        current.selectedView() == MarketScreenerContentV1.ViewV1.HEATMAP
            && !current.heatTiles().isEmpty();
    boolean nextHeatmapVisible =
        next.selectedView() == MarketScreenerContentV1.ViewV1.HEATMAP
            && !next.heatTiles().isEmpty();
    return currentSummaryVisible == nextSummaryVisible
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
      UiTheme.Colors colors = context.theme().colors();
      UiRoundedGlassPaintV1.fillPanel(context, bounds, colors.surface(), 0.94f, 18f);
      UiRoundedGlassPaintV1.outlinePanel(context, bounds, colors.border(), 0.18f, 1f, 18f);
      UiRoundedGlassPaintV1.fill(
          context,
          UiRect.of(bounds.x() + 4f, bounds.y() + 11f, 4f, Math.max(1f, bounds.height() - 22f)),
          colors.focus(),
          0.94f,
          2f);
    }
  }
}
