/*
 * 职责：把只读数据规格组合为页签、换行工具按钮、唯一滚动正文、指标卡条、表格、动作列表、日历和分页。
 * 输入/输出：业务页面的内容规格输出版本化 retained 节点、稳定焦点顺序和动作按钮查询。
 * 不变量：正文只有一个 ScrollView；按钮按真实文本测量换行且不相互覆盖；行选择由稳定 ID 恢复。
 * 边界：不读取运行时或业务值，不执行交易；点击只调用内容规格注入的回调。
 * 失败语义：重复动作 ID、空动态或非法尺寸立即拒绝；禁用动作不接受输入。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;
import org.sectorbourse.ui.WorkstationButtonRowLayoutV1;

/** 订单、成交、持仓、账户、活动托盘和失效检查器共同使用的只读 retained 视图。 */
public final class ReadOnlyDataViewV1 extends UiContainer implements RetainedPageViewV1 {
  private static final int TAB_HEIGHT = 30;
  private static final int TAB_GAP = 2;
  private static final int TOOLBAR_SIDE_PADDING = 6;
  private static final int TOOLBAR_GAP = 4;
  private static final int TOOLBAR_BUTTON_HEIGHT = 26;
  private static final int TOOLBAR_ROW_GAP = 2;
  private static final int CONTENT_PADDING = 5;
  private static final int PAGER_HEIGHT = 30;
  private static final int PAGER_BUTTON_WIDTH = 78;
  private static final int PAGER_BUTTON_HEIGHT = 20;
  private static final int PAGER_SIDE_PADDING = 6;
  private static final int PAGER_STATUS_GAP = 8;

  private final int width;
  private final int height;
  private final Tabs tabs;
  private final List<Button> toolbarButtons;
  private final List<UiRect> toolbarRowRects = new ArrayList<UiRect>();
  private final ScrollView scrollView;
  private final List<Table> tables;
  private final List<Button> cardButtons;
  private final List<MetricStripViewV1> leadingMetrics;
  private final List<Button> calendarButtons;
  private final Map<String, Button> actionButtons;
  private final Button previousButton;
  private final Text pagerStatus;
  private final Button nextButton;
  private final ReadOnlyDataContentV1.PagerV1 pager;
  private final boolean portholeEnabled;
  private final String chainSurface;

  public ReadOnlyDataViewV1(int width, int height, ReadOnlyDataContentV1 content) {
    this(width, height, content, false);
  }

  /** 创建只读页面视图；{@code allowPorthole=true} 时允许在真实内容下方的剩余空间显示飞船舷窗。 */
  public ReadOnlyDataViewV1(
      int width, int height, ReadOnlyDataContentV1 content, boolean allowPorthole) {
    this(width, height, content, allowPorthole, "");
  }

  /**
   * 创建只读页面视图，并允许内容模型显式声明数据链表面。
   *
   * <p>大多数页面可从动作、页签和表格推断表面；只有指标卡等无动作页面必须由调用方明确传入 {@code chainSurfaceHint}，避免把观景台错误归入诊断数据链。
   */
  public ReadOnlyDataViewV1(
      int width,
      int height,
      ReadOnlyDataContentV1 content,
      boolean allowPorthole,
      String chainSurfaceHint) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("read-only data view requires positive size");
    }
    ReadOnlyDataContentV1 checked = Objects.requireNonNull(content, "content");
    this.width = width;
    this.height = height;
    this.portholeEnabled = allowPorthole;
    this.pager = checked.pager();
    String hint = chainSurfaceHint == null ? "" : chainSurfaceHint.trim();
    this.chainSurface = hint.isEmpty() ? inferChainSurface(checked) : hint;
    bindReadOnlyFields(chainSurface);
    this.actionButtons = new HashMap<String, Button>();
    this.cardButtons = new ArrayList<Button>();
    this.leadingMetrics = new ArrayList<MetricStripViewV1>();
    this.calendarButtons = new ArrayList<Button>();
    if (checked.tabLabels().size() > 1) {
      tabs =
          new Tabs(
              UiStyle.of().height(TAB_HEIGHT).padding(3),
              checked.tabLabels(),
              UiTextStyle.singleLine("insignia15LTaa", 15)
                  .alignment(UiTextAlignment.CENTER)
                  .wrap(true, 2)
                  .ellipsize(false),
              UiTheme.defaults().colors().focus(),
              UiTheme.defaults().colors().mutedText(),
              checked.selectedTabIndex(),
              checked.tabListener());
      UiProductionDataChainV1.bindControl(tabs, "@account-activity-tab");
    } else {
      tabs = null;
    }
    toolbarButtons = new ArrayList<Button>();
    for (ReadOnlyDataContentV1.ActionV1 action : checked.toolbarActions()) {
      Button button = createActionButton(action, false);
      toolbarButtons.add(button);
    }
    if (toolbarButtons.size() >= 2) {
      for (Button button : toolbarButtons) {
        button.setGrouped(true);
      }
    }
    boolean marketInspector = "market".equals(chainSurface);
    Column body =
        new Column(
            UiStyle.of()
                .fillWidth(true)
                .padding(marketInspector ? 12 : 10)
                .gap(marketInspector ? 10 : 8));
    tables = new ArrayList<Table>();
    boolean leadingMetricPhase = "orders".equals(chainSurface) || "account".equals(chainSurface);
    if (marketInspector) {
      // 行情检查器内部按“公司头卡 / 指标条 / 每张表独立卡 / 动作卡”分组。
      // 通用只读页仍走原平铺结构，避免本页的视觉分隔意外改变订单/观景台等页面。
      addMarketInspectorBlocks(body, checked.blocks());
    } else {
      for (ReadOnlyDataContentV1.BlockV1 block : checked.blocks()) {
        // 订单和账户的首组指标卡固定在筛选栏上方；其余内容才进入唯一滚动正文。
        if (leadingMetricPhase && block instanceof ReadOnlyDataContentV1.MetricsV1) {
          addLeadingMetricsBlock((ReadOnlyDataContentV1.MetricsV1) block);
          continue;
        }
        leadingMetricPhase = false;
        addStandardReadOnlyBlock(body, block);
      }
    }
    scrollView = new ScrollView(UiStyle.of().fillWidth(true).padding(CONTENT_PADDING), body);
    if (tabs != null) {
      addChild(tabs);
    }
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
              UiTextStyle.singleLine("insignia15LTaa", 14).alignment(UiTextAlignment.CENTER),
              UiTheme.defaults().colors().focus(),
              ignored -> {
                pager.previousAction().run();
                return true;
              });
      previousButton.setEnabled(pager.previousEnabled());
      UiProductionDataChainV1.bindControl(
          previousButton,
          "orders".equals(chainSurface)
              ? "@account-activity-previous"
              : "account".equals(chainSurface)
                  ? "@account-activity-previous"
                  : "@company-news-previous");
      pagerStatus =
          new Text(
              UiStyle.of().fillWidth(true),
              pager.status(),
              UiTextStyle.singleLine("insignia15LTaa", 14).alignment(UiTextAlignment.CENTER),
              UiTheme.defaults().colors().mutedText(),
              1f);
      nextButton =
          new Button(
              UiStyle.fixed(PAGER_BUTTON_WIDTH, PAGER_BUTTON_HEIGHT),
              pager.nextLabel(),
              UiTextStyle.singleLine("insignia15LTaa", 14).alignment(UiTextAlignment.CENTER),
              UiTheme.defaults().colors().text(),
              ignored -> {
                pager.nextAction().run();
                return true;
              });
      nextButton.setEnabled(pager.nextEnabled());
      UiProductionDataChainV1.bindControl(
          nextButton,
          "orders".equals(chainSurface)
              ? "@account-activity-next"
              : "account".equals(chainSurface) ? "@account-activity-next" : "@company-news-next");
      addChild(previousButton);
      addChild(pagerStatus);
      addChild(nextButton);
    }
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (bounds().isPositive() && "market".equals(chainSurface)) {
      UiTheme.Colors colors = context.theme().colors();
      // 行情检查器以完整不透明内衬作为分组底，父级面板的流动高光只能停留在外框，
      // 不会再穿过表卡之间的半透明区域形成像滚动条一样的竖向残影。
      UiRect surface =
          UiRect.of(
              bounds().x() + 2f,
              bounds().y() + 2f,
              Math.max(1f, bounds().width() - 4f),
              Math.max(1f, bounds().height() - 4f));
      UiRoundedGlassPaintV1.fillPanel(
          context,
          surface,
          colors.surfaceAlternate(),
          1f,
          Math.max(0f, UiRoundedGlassPaintV1.panelRadius(context) - 2f));
    }
    for (UiRect row : toolbarRowRects) {
      if (row.isPositive()) {
        UiRoundedGlassPaintV1.groove(
            context, row, Math.max(1f, UiRoundedGlassPaintV1.controlRadius(context)));
      }
    }
    if (bounds().isPositive()) {
      UiTheme.Colors colors = context.theme().colors();
      UiRoundedGlassPaintV1.paintGlassAccents(
          context,
          bounds(),
          colors.focus(),
          colors.info(),
          colors.warning(),
          0.70f,
          UiRoundedGlassPaintV1.panelRadius(context));
    }
    super.paint(context);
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
          "The view owns the scroll viewport and the UI root intentionally registers it.")
  public ScrollView scrollView() {
    return scrollView;
  }

  /**
   * 返回由真实内容测量结果决定的底部剩余观察窗；内容填满或未启用舷窗时为空矩形。
   *
   * <p>预览和运行时都读取这同一份局部几何，不各自写死坐标。
   */
  public UiRect portholeBounds() {
    if (!portholeEnabled) {
      return UiRect.EMPTY;
    }
    UiRect viewport = scrollView.contentViewport();
    if (!viewport.isPositive()) {
      return UiRect.EMPTY;
    }
    TradingWorkstationLayoutV1.Bounds remaining =
        TradingWorkstationPortholeV1.remainingInViewport(
            viewport.x(),
            viewport.y(),
            viewport.width(),
            viewport.height(),
            scrollView.contentHeight(),
            CONTENT_PADDING);
    return remaining == null
        ? UiRect.EMPTY
        : UiRect.of(remaining.x(), remaining.y(), remaining.width(), remaining.height());
  }

  public List<Button> toolbarButtons() {
    return Collections.unmodifiableList(new ArrayList<Button>(toolbarButtons));
  }

  public List<Table> tables() {
    return Collections.unmodifiableList(new ArrayList<Table>(tables));
  }

  /** 返回月历的 30 个日期按钮，供焦点、点击和状态证据复用。 */
  public List<Button> calendarButtons() {
    return Collections.unmodifiableList(new ArrayList<Button>(calendarButtons));
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The view owns the action button and callers register or inspect retained state.")
  public Button action(String id) {
    Button button = actionButtons.get(id);
    if (button == null) {
      throw new IllegalArgumentException("unknown action id: " + id);
    }
    return button;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the pager button and the UI root intentionally registers it.")
  public Button previousButton() {
    return previousButton;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the pager button and the UI root intentionally registers it.")
  public Button nextButton() {
    return nextButton;
  }

  public List<UiNode> focusTargets() {
    List<UiNode> result = new ArrayList<UiNode>();
    if (tabs != null) {
      result.add(tabs);
    }
    result.addAll(toolbarButtons);
    result.addAll(cardButtons);
    result.addAll(calendarButtons);
    result.add(scrollView);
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
    int cursorY = 0;
    for (MetricStripViewV1 metric : leadingMetrics) {
      int metricWidth = Math.max(1, viewWidth - 12);
      MeasureResult measured =
          metric.measure(MeasureSpec.exactly(metricWidth), MeasureSpec.unspecified(), context);
      int metricHeight = Math.max(1, measured.height());
      UiLayoutPass.layoutChild(metric, UiRect.of(6, cursorY, metricWidth, metricHeight), context);
      cursorY += metricHeight + 6;
    }
    if (tabs != null) {
      UiLayoutPass.layoutChild(tabs, UiRect.of(0, cursorY, viewWidth, TAB_HEIGHT), context);
      cursorY += TAB_HEIGHT + TAB_GAP;
    }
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
    int pagerY = Math.max(cursorY, viewHeight - PAGER_BUTTON_HEIGHT - 5);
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
      preferred.add(Float.valueOf(Math.min(available, Math.max(1, measured.width()))));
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
      WorkstationButtonRowLayoutV1.LayoutV1 row =
          WorkstationButtonRowLayoutV1.fit(
              TOOLBAR_SIDE_PADDING,
              available,
              TOOLBAR_GAP,
              toFloatArray(rowWidths),
              toFloatArray(rowWidths));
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
      if (toolbarButtons.size() >= 2) {
        float rowLeft = Math.max(0f, Math.round(row.position(0)) - 2f);
        float rowRight =
            Math.min(
                viewWidth,
                Math.round(row.position(rowIndices.size() - 1) + row.width(rowIndices.size() - 1))
                    + 2f);
        if (rowRight > rowLeft) {
          toolbarRowRects.add(UiRect.of(rowLeft, y, rowRight - rowLeft, TOOLBAR_BUTTON_HEIGHT));
        }
      }
      y += TOOLBAR_BUTTON_HEIGHT + TOOLBAR_ROW_GAP;
    }
    return y;
  }

  private static float[] toFloatArray(List<Float> values) {
    float[] result = new float[values.size()];
    for (int index = 0; index < result.length; index++) {
      result[index] = values.get(index).floatValue();
    }
    return result;
  }

  private Button createActionButton(ReadOnlyDataContentV1.ActionV1 action, boolean fillWidth) {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    int textColor = colors.info();
    if ("market".equals(chainSurface) && fillWidth) {
      // 行情检查器把主操作与次级操作分出层级：进入交易使用蓝色强调，
      // 自选/移除自选保持中性白底，避免两个同等权重按钮并排显得整块面板没有焦点。
      textColor = "market-enter-trade".equals(action.id()) ? colors.focus() : colors.text();
    }
    UiStyle style =
        UiStyle.of()
            .height(fillWidth ? 23 : TOOLBAR_BUTTON_HEIGHT)
            .padding(fillWidth ? 4 : 5)
            .fillWidth(fillWidth);
    Button button =
        new Button(
            style,
            action.label(),
            UiTextStyle.singleLine("insignia15LTaa", fillWidth ? 14 : 15)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, fillWidth ? 1 : 2)
                .ellipsize(fillWidth),
            textColor,
            colors.focus(),
            ignored -> {
              action.activation().run();
              return true;
            });
    button.setEnabled(action.enabled());
    button.setSelected(action.selected());
    UiProductionDataChainV1.bindControl(
        button, "row".equals(action.id()) ? "@order-row-select" : action.id());
    if (actionButtons.put(action.id(), button) != null) {
      throw new IllegalArgumentException("duplicate action id: " + action.id());
    }
    return button;
  }

  private void addTextBlock(Column body, ReadOnlyDataContentV1.TextV1 block) {
    TextRole role = role(block.role());
    int colorArgb = block.colorArgb() != 0 ? block.colorArgb() : block.tone().argb();
    body.addChild(
        new Text(
            UiStyle.of().fillWidth(true),
            block.text(),
            role.textStyle,
            colorArgb,
            1f,
            block.highlightText(),
            block.highlightColorArgb()));
  }

  /** 行情检查器专用分组：连续说明文字合成一张公司头卡，表格与动作各入独立卡片， 指标条直接铺在检查器底色上，让三张数值卡本身承担一组视觉层级。 */
  private void addMarketInspectorBlocks(Column body, List<ReadOnlyDataContentV1.BlockV1> blocks) {
    int index = 0;
    while (index < blocks.size()) {
      ReadOnlyDataContentV1.BlockV1 block = blocks.get(index);
      if (block instanceof ReadOnlyDataContentV1.TextV1) {
        Column card = new Column(UiStyle.of().fillWidth(true).padding(12).gap(4));
        while (index < blocks.size() && blocks.get(index) instanceof ReadOnlyDataContentV1.TextV1) {
          addTextBlock(card, (ReadOnlyDataContentV1.TextV1) blocks.get(index));
          index++;
        }
        body.addChild(new Stack(UiStyle.of().fillWidth(true), new ReadOnlyBlockBackdropV1(), card));
        continue;
      }
      if (block instanceof ReadOnlyDataContentV1.MetricsV1) {
        addMetricsBlock(body, (ReadOnlyDataContentV1.MetricsV1) block);
        index++;
        continue;
      }
      Column card = new Column(UiStyle.of().fillWidth(true).padding(12).gap(6));
      if (block instanceof ReadOnlyDataContentV1.TableV1) {
        addTableBlock(card, (ReadOnlyDataContentV1.TableV1) block);
      } else if (block instanceof ReadOnlyDataContentV1.ActionListV1) {
        addActionListBlock(card, (ReadOnlyDataContentV1.ActionListV1) block);
      } else if (block instanceof ReadOnlyDataContentV1.CardGridV1) {
        addCardGridBlock(card, (ReadOnlyDataContentV1.CardGridV1) block);
      } else if (block instanceof ReadOnlyDataContentV1.ProgressV1) {
        addProgressBlock(card, (ReadOnlyDataContentV1.ProgressV1) block);
      } else if (block instanceof ReadOnlyDataContentV1.CalendarV1) {
        addCalendarBlock(card, (ReadOnlyDataContentV1.CalendarV1) block);
      } else {
        throw new IllegalArgumentException("unsupported read-only data block");
      }
      body.addChild(new Stack(UiStyle.of().fillWidth(true), new ReadOnlyBlockBackdropV1(), card));
      index++;
    }
  }

  /** 统一分派非行情页面的平铺正文块。 */
  private void addStandardReadOnlyBlock(Column body, ReadOnlyDataContentV1.BlockV1 block) {
    if (block instanceof ReadOnlyDataContentV1.TextV1) {
      addTextBlock(body, (ReadOnlyDataContentV1.TextV1) block);
    } else if (block instanceof ReadOnlyDataContentV1.TableV1) {
      addTableBlock(body, (ReadOnlyDataContentV1.TableV1) block);
    } else if (block instanceof ReadOnlyDataContentV1.ActionListV1) {
      addActionListBlock(body, (ReadOnlyDataContentV1.ActionListV1) block);
    } else if (block instanceof ReadOnlyDataContentV1.MetricsV1) {
      addMetricsBlock(body, (ReadOnlyDataContentV1.MetricsV1) block);
    } else if (block instanceof ReadOnlyDataContentV1.CardGridV1) {
      addCardGridBlock(body, (ReadOnlyDataContentV1.CardGridV1) block);
    } else if (block instanceof ReadOnlyDataContentV1.ProgressV1) {
      addProgressBlock(body, (ReadOnlyDataContentV1.ProgressV1) block);
    } else if (block instanceof ReadOnlyDataContentV1.CalendarV1) {
      addCalendarBlock(body, (ReadOnlyDataContentV1.CalendarV1) block);
    } else {
      throw new IllegalArgumentException("unsupported read-only data block");
    }
  }

  private void addTableBlock(Column body, ReadOnlyDataContentV1.TableV1 block) {
    if (!block.title().isEmpty()) {
      body.addChild(
          new Text(
              UiStyle.of().fillWidth(true),
              block.title(),
              role(ReadOnlyDataContentV1.TextRoleV1.SECTION).textStyle,
              UiTheme.defaults().colors().mutedText(),
              1f));
    }
    List<Table.Column> columns = new ArrayList<Table.Column>(block.columns().size());
    for (ReadOnlyDataContentV1.ColumnV1 column : block.columns()) {
      columns.add(
          new Table.Column(
              column.header(), column.weight(), column.minimumWidth(), column.alignment()));
    }
    List<Table.Row> rows = new ArrayList<Table.Row>(block.rows().size());
    for (ReadOnlyDataContentV1.RowV1 row : block.rows()) {
      rows.add(
          new Table.Row(
              row.rowId(),
              row.cells(),
              row.tone().argb(),
              row.highlightColumnIndex(),
              row.highlightText(),
              row.highlightColorArgb()));
    }
    Table table =
        new Table(
            UiStyle.of().fillWidth(true),
            columns,
            rows,
            UiTextStyle.singleLine("default", 14).wrap(true, 4).ellipsize(false).lineGap(1),
            UiTheme.defaults().colors().mutedText(),
            UiTheme.defaults().colors().text(),
            30,
            6,
            30,
            block.selectionListener());
    if ("orders".equals(chainSurface)) {
      UiProductionDataChainV1.bindControl(table, "@order-row-select");
    }
    if (!block.selectedRowId().isEmpty()) {
      table.selectRowId(block.selectedRowId());
    }
    tables.add(table);
    body.addChild(table);
  }

  private void addActionListBlock(Column body, ReadOnlyDataContentV1.ActionListV1 block) {
    if (!block.title().isEmpty()) {
      body.addChild(
          new Text(
              UiStyle.of().fillWidth(true),
              block.title(),
              role(ReadOnlyDataContentV1.TextRoleV1.SECTION).textStyle,
              UiTheme.defaults().colors().mutedText(),
              1f));
    }
    for (ReadOnlyDataContentV1.ActionV1 action : block.actions()) {
      Button button = createActionButton(action, true);
      UiProductionDataChainV1.bindControl(button, action.id());
      body.addChild(button);
    }
  }

  /**
   * 把只读指标块构造为共享指标条。
   *
   * <p>指标卡只展示调用方已经格式化好的文字；布局宽度按当前只读面板宽度估算，行数由指标数量 自然增长，不设固定业务上限。
   */
  private void addMetricsBlock(Column body, ReadOnlyDataContentV1.MetricsV1 block) {
    if (!block.title().isEmpty()) {
      body.addChild(
          new Text(
              UiStyle.of().fillWidth(true),
              block.title(),
              role(ReadOnlyDataContentV1.TextRoleV1.SECTION).textStyle,
              UiTheme.defaults().colors().mutedText(),
              1f));
    }
    List<MetricStripViewV1.MetricV1> metrics =
        new ArrayList<MetricStripViewV1.MetricV1>(block.metrics().size());
    for (ReadOnlyDataContentV1.MetricV1 metric : block.metrics()) {
      metrics.add(
          new MetricStripViewV1.MetricV1(
              metric.label(), metric.value(), metric.caption(), metric.tone().argb()));
    }
    int metricWidth = Math.max(1, width - ("market".equals(chainSurface) ? 44 : 20));
    body.addChild(new MetricStripViewV1(metricWidth, metrics));
  }

  /** 构造固定在滚动区上方的指标条，保持与正文指标块相同的配色和文本测量。 */
  private void addLeadingMetricsBlock(ReadOnlyDataContentV1.MetricsV1 block) {
    List<MetricStripViewV1.MetricV1> metrics =
        new ArrayList<MetricStripViewV1.MetricV1>(block.metrics().size());
    for (ReadOnlyDataContentV1.MetricV1 metric : block.metrics()) {
      metrics.add(
          new MetricStripViewV1.MetricV1(
              metric.label(), metric.value(), metric.caption(), metric.tone().argb()));
    }
    MetricStripViewV1 strip = new MetricStripViewV1(Math.max(1, width - 12), metrics);
    leadingMetrics.add(strip);
    addChild(strip);
  }

  /**
   * 把订单卡片网格挂入唯一正文列。
   *
   * <p>网格内部每张卡片都有真实 Button 命中层，这里把按钮纳入焦点顺序但不另建滚动容器。外层 ScrollView 继续独占滚动；卡片点击通过内容注入的回调回到
   * Presenter，从而保持选中状态与业务快照同源。
   */
  private void addCardGridBlock(Column body, ReadOnlyDataContentV1.CardGridV1 block) {
    CardGridViewV1 grid = new CardGridViewV1(Math.max(1, width - 20), block.content());
    cardButtons.addAll(grid.buttons());
    body.addChild(grid);
  }

  /** 进度面板只展示调用方已计算好的比例，不拥有业务计算或点击状态。 */
  private void addProgressBlock(Column body, ReadOnlyDataContentV1.ProgressV1 block) {
    body.addChild(new ProgressPanelViewV1(Math.max(1, width - 20), block.content()));
  }

  private void addCalendarBlock(Column body, ReadOnlyDataContentV1.CalendarV1 block) {
    if (!block.title().isEmpty()) {
      body.addChild(
          new Text(
              UiStyle.of().fillWidth(true),
              block.title(),
              role(ReadOnlyDataContentV1.TextRoleV1.SECTION).textStyle,
              UiTheme.defaults().colors().mutedText(),
              1f));
    }
    List<GridTrack> columns = new ArrayList<GridTrack>(6);
    for (int index = 0; index < 6; index++) {
      columns.add(GridTrack.weight(1f).min(48));
    }
    List<GridTrack> rows = new ArrayList<GridTrack>(5);
    for (int index = 0; index < 5; index++) {
      rows.add(GridTrack.weight(1f).min(52));
    }
    List<UiNode> cells = new ArrayList<UiNode>(30);
    for (ReadOnlyDataContentV1.CalendarDayV1 day : block.days()) {
      Button button =
          new Button(
              UiStyle.of().fillWidth(true).fillHeight(true).padding(4),
              day.label(),
              UiTextStyle.singleLine("default", 14)
                  .alignment(UiTextAlignment.CENTER)
                  .wrap(true, 2)
                  .ellipsize(false)
                  .lineGap(2),
              day.tone().argb(),
              UiTheme.defaults().colors().focus(),
              ignored -> {
                day.activation().run();
                return true;
              });
      button.setCalendarCell(true);
      button.setEnabled(day.enabled());
      button.setSelected(day.selected());
      // 月历日期是 retained 交互控件；绑定必须先于入树完成，漏登记由构造期门禁直接拒绝。
      UiProductionDataChainV1.bindControl(button, "@account-calendar-day");
      calendarButtons.add(button);
      cells.add(button);
    }
    Grid grid =
        new Grid(UiStyle.of().fillWidth(true).gap(4), columns, rows, cells.toArray(new UiNode[0]));
    body.addChild(grid);
  }

  private void bindReadOnlyFields(String surface) {
    if ("orders".equals(surface)) {
      UiProductionDataChainV1.bindField(this, "orders.rows");
      UiProductionDataChainV1.bindField(this, "orders.total_count");
      UiProductionDataChainV1.bindField(this, "orders.visible_count");
      UiProductionDataChainV1.bindField(this, "orders.selected");
      UiProductionDataChainV1.bindField(this, "orders.history");
      UiProductionDataChainV1.bindField(this, "orders.filter");
    } else if ("account".equals(surface)) {
      UiProductionDataChainV1.bindField(this, "account.summary");
      UiProductionDataChainV1.bindField(this, "account.positions");
      UiProductionDataChainV1.bindField(this, "account.ledger");
      UiProductionDataChainV1.bindField(this, "account.fills");
      UiProductionDataChainV1.bindField(this, "account.calendar");
      UiProductionDataChainV1.bindField(this, "account.activity.rows");
      UiProductionDataChainV1.bindField(this, "account.activity.total_count");
      UiProductionDataChainV1.bindField(this, "account.activity.visible_count");
      UiProductionDataChainV1.bindField(this, "account.activity.mode");
      UiProductionDataChainV1.bindField(this, "risk.summary");
      UiProductionDataChainV1.bindField(this, "risk.timeline");
      UiProductionDataChainV1.bindField(this, "risk.timeline.total_count");
      UiProductionDataChainV1.bindField(this, "risk.timeline.visible_count");
    } else if ("market".equals(surface)) {
      UiProductionDataChainV1.bindField(this, "market.inspector");
      UiProductionDataChainV1.bindField(this, "watchlist.preferences");
      UiProductionDataChainV1.bindField(this, "market.watchlist.rows");
    } else if ("porthole".equals(surface)) {
      // 观景台只读取账户与运行时摘要；不复用诊断字段，也不写入任何资金或风险状态。
      UiProductionDataChainV1.bindField(this, "workspace.header");
      UiProductionDataChainV1.bindField(this, "account.summary");
      UiProductionDataChainV1.bindField(this, "account.positions");
      UiProductionDataChainV1.bindField(this, "account.wallet");
    } else {
      UiProductionDataChainV1.bindField(this, "diagnostics.runtime");
      UiProductionDataChainV1.bindField(this, "diagnostics.persistence");
      UiProductionDataChainV1.bindField(this, "diagnostics.market_health");
      UiProductionDataChainV1.bindField(this, "diagnostics.risk_timeline");
    }
  }

  private static String inferChainSurface(ReadOnlyDataContentV1 content) {
    for (ReadOnlyDataContentV1.ActionV1 action : content.toolbarActions()) {
      if ("order-view".equals(action.id()) || "order-filter".equals(action.id())) {
        return "orders";
      }
    }
    for (ReadOnlyDataContentV1.BlockV1 block : content.blocks()) {
      if (block instanceof ReadOnlyDataContentV1.ActionListV1) {
        for (ReadOnlyDataContentV1.ActionV1 action :
            ((ReadOnlyDataContentV1.ActionListV1) block).actions()) {
          if ("market-enter-trade".equals(action.id()) || "market-watchlist".equals(action.id())) {
            return "market";
          }
          if ("cancel-selected-order".equals(action.id())) {
            return "orders";
          }
        }
      }
    }
    if (!content.tabLabels().isEmpty()) {
      return "account";
    }
    return "diagnostics";
  }

  private static TextRole role(ReadOnlyDataContentV1.TextRoleV1 role) {
    switch (role) {
      case SECTION:
        return new TextRole(
            UiTextStyle.singleLine("insignia15LTaa", 18).wrap(true, 2).ellipsize(false));
      case CAPTION:
        return new TextRole(
            UiTextStyle.singleLine("insignia15LTaa", 18)
                .wrap(true, 12)
                .ellipsize(false)
                .lineGap(1));
      case BODY:
      default:
        return new TextRole(
            UiTextStyle.singleLine("default", 15).wrap(true, 96).ellipsize(false).lineGap(2));
    }
  }

  /** 行情检查器内的白色分组卡；只提供底板与轮廓，所有内容仍由原 retained 块承载。 */
  private static final class ReadOnlyBlockBackdropV1 extends UiNode {
    private ReadOnlyBlockBackdropV1() {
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
      UiRoundedGlassPaintV1.fillPanel(context, bounds, colors.surface(), 1f, 12f);
      // 白卡负责主要层级，左侧短强调条只给分组一个视觉锚点；深色主题下边框略清楚但不形成黑盒。
      UiRoundedGlassPaintV1.outlinePanel(context, bounds, colors.border(), 0.52f, 1f, 12f);
      UiRoundedGlassPaintV1.fill(
          context,
          UiRect.of(bounds.x() + 12f, bounds.y() + 1.2f, Math.max(1f, bounds.width() - 24f), 1f),
          colors.surface(),
          0.56f,
          1f);
      UiRoundedGlassPaintV1.fill(
          context,
          UiRect.of(
              bounds.x() + 1.2f,
              bounds.y() + 12f,
              3f,
              Math.max(8f, Math.min(34f, bounds.height() - 24f))),
          colors.focus(),
          0.78f,
          1.5f);
      uiRectBottomHairline(context, bounds, colors.border());
    }

    private static void uiRectBottomHairline(UiRenderContext context, UiRect bounds, int argb) {
      UiRoundedGlassPaintV1.fill(
          context,
          UiRect.of(bounds.x() + 12f, bounds.bottom() - 1f, Math.max(1f, bounds.width() - 24f), 1f),
          argb,
          0.20f,
          1f);
    }
  }

  private static final class TextRole {
    private final UiTextStyle textStyle;

    private TextRole(UiTextStyle textStyle) {
      this.textStyle = textStyle;
    }
  }
}
