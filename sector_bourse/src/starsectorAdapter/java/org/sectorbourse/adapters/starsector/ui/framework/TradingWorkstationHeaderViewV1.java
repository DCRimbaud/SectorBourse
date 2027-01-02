/*
 * 职责：以 0.10.0 命令栏结构组合导航胶囊、行业条、预留入口、时钟、资金、舷窗和关闭。
 * 输入/输出：Presenter/预览提供不可变内容与动作，本节点输出唯一 retained 命令栏子树。
 * 不变量：所有子节点使用 TradingWorkstationHeaderLayoutV1 的同一几何；左组从左排布，右侧
 *         账户组从右锚定；动态时钟/资金刷新原地改 Text，不重建导航按钮或丢失焦点。
 * 边界：外圈装甲底板由共享壳层负责；本节点只画内部卡片、凹槽和控件，不读取业务状态。
 * 失败语义：非法宽高、空导航或缺失必要文案立即拒绝；禁用入口不得伪造业务动作。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationHeaderLayoutV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** 0.10.0 交易终端顶部命令栏的生产 retained 组件树。 */
public final class TradingWorkstationHeaderViewV1 extends UiContainer {
  /**
   * 导航数据模型。
   *
   * <p>字段依次对应：五项一级工作区、独立舷窗入口、交易总监占位、指数占位与行业涨跌条。 旧构造器参数名保留为诊断/详情/暂停仅是二进制兼容，生产 Presenter 始终传入语义明确的
   * 舷窗/交易总监/指数项，不再把三个未来入口塞进旧尾部动作槽。
   */
  public static final class Navigation {
    private final List<TradingNavigationViewV1.Item> primaryItems;
    private final TradingNavigationViewV1.Item portholeItem;
    private final TradingNavigationViewV1.Item tradeDirectorItem;
    private final TradingNavigationViewV1.Item indexItem;
    private final String status;
    private final List<SectorBreadthTableViewV1.EntryV1> sectorBreadthEntries;

    public Navigation(
        List<TradingNavigationViewV1.Item> primaryItems,
        TradingNavigationViewV1.Item portholeItem,
        TradingNavigationViewV1.Item tradeDirectorItem,
        TradingNavigationViewV1.Item indexItem,
        String status) {
      this(
          primaryItems,
          portholeItem,
          tradeDirectorItem,
          indexItem,
          status,
          Collections.<SectorBreadthTableViewV1.EntryV1>emptyList());
    }

    public Navigation(
        List<TradingNavigationViewV1.Item> primaryItems,
        TradingNavigationViewV1.Item portholeItem,
        TradingNavigationViewV1.Item tradeDirectorItem,
        TradingNavigationViewV1.Item indexItem,
        List<SectorBreadthTableViewV1.EntryV1> sectorBreadthEntries) {
      this(primaryItems, portholeItem, tradeDirectorItem, indexItem, "", sectorBreadthEntries);
    }

    private Navigation(
        List<TradingNavigationViewV1.Item> primaryItems,
        TradingNavigationViewV1.Item portholeItem,
        TradingNavigationViewV1.Item tradeDirectorItem,
        TradingNavigationViewV1.Item indexItem,
        String status,
        List<SectorBreadthTableViewV1.EntryV1> sectorBreadthEntries) {
      Objects.requireNonNull(primaryItems, "primaryItems");
      if (primaryItems.isEmpty()) {
        throw new IllegalArgumentException("primaryItems must not be empty");
      }
      this.primaryItems =
          Collections.unmodifiableList(new ArrayList<TradingNavigationViewV1.Item>(primaryItems));
      this.portholeItem = portholeItem;
      this.tradeDirectorItem = tradeDirectorItem;
      this.indexItem = indexItem;
      this.status = status == null ? "" : status;
      this.sectorBreadthEntries =
          sectorBreadthEntries == null
              ? Collections.<SectorBreadthTableViewV1.EntryV1>emptyList()
              : Collections.unmodifiableList(
                  new ArrayList<SectorBreadthTableViewV1.EntryV1>(sectorBreadthEntries));
    }

    public List<TradingNavigationViewV1.Item> primaryItems() {
      return primaryItems;
    }

    public TradingNavigationViewV1.Item portholeItem() {
      return portholeItem;
    }

    public TradingNavigationViewV1.Item tradeDirectorItem() {
      return tradeDirectorItem;
    }

    public TradingNavigationViewV1.Item indexItem() {
      return indexItem;
    }

    public String status() {
      return status;
    }

    public List<SectorBreadthTableViewV1.EntryV1> sectorBreadthEntries() {
      return sectorBreadthEntries;
    }

    /** 兼容旧源码访问器；新调用方应使用语义明确的 portholeItem()。 */
    public TradingNavigationViewV1.Item diagnosticsItem() {
      return portholeItem;
    }

    /** 兼容旧源码访问器；新调用方应使用 tradeDirectorItem()。 */
    public TradingNavigationViewV1.Item inspectorItem() {
      return tradeDirectorItem;
    }

    /** 兼容旧源码访问器；新调用方应使用 indexItem()。 */
    public TradingNavigationViewV1.Item pauseItem() {
      return indexItem;
    }
  }

  /** 顶栏一次更新的不可变展示内容。 */
  public static final class Content {
    private final String clockDate;
    private final String clockTime;
    private final List<FundsMetricV1> fundsMetrics;
    private final String closeLabel;
    private final Runnable closeAction;
    private final Navigation navigation;

    public Content(
        String clockDate,
        String clockTime,
        List<FundsMetricV1> fundsMetrics,
        String closeLabel,
        Runnable closeAction,
        Navigation navigation) {
      this.clockDate = requireText(clockDate, "clockDate");
      this.clockTime = requireText(clockTime, "clockTime");
      if (fundsMetrics == null || fundsMetrics.size() != 4) {
        throw new IllegalArgumentException("fundsMetrics must contain exactly four metrics");
      }
      this.fundsMetrics = Collections.unmodifiableList(new ArrayList<FundsMetricV1>(fundsMetrics));
      this.closeLabel = requireText(closeLabel, "closeLabel");
      this.closeAction = Objects.requireNonNull(closeAction, "closeAction");
      this.navigation = Objects.requireNonNull(navigation, "navigation");
    }

    public Navigation navigation() {
      return navigation;
    }
  }

  /** 顶栏资金摘要的单个“标签 + 数值”单元。 */
  public static final class FundsMetricV1 {
    private final String label;
    private final String value;

    public FundsMetricV1(String label, String value) {
      this.label = requireText(label, "label");
      this.value = requireText(value, "value");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }
  }

  private static final UiTextStyle CLOCK_DATE_STYLE =
      UiTextStyle.singleLine("default11", 18).alignment(UiTextAlignment.CENTER).ellipsize(true);
  private static final UiTextStyle CLOCK_TIME_STYLE =
      UiTextStyle.singleLine("default12bold", 20).alignment(UiTextAlignment.CENTER).ellipsize(true);
  private static final UiTextStyle METRIC_LABEL_STYLE =
      UiTextStyle.singleLine("default10", 18).ellipsize(true);
  private static final UiTextStyle METRIC_VALUE_STYLE =
      UiTextStyle.singleLine("default12bold", 20).alignment(UiTextAlignment.RIGHT).ellipsize(true);
  private static final UiTextStyle CONTROL_LABEL_STYLE =
      UiTextStyle.singleLine("default12", 20).ellipsize(true);

  private final int width;
  private final int height;
  private final float navigationItemWidth;
  private final int navigationItemCount;
  private final TradingNavigationViewV1 navigationView;
  private final SectorBreadthTableViewV1 sectorBreadthView;
  private final Button tradeDirectorButton;
  private final Button indexButton;
  private final Text clockDate;
  private final Text clockTime;
  private final Text[] fundsText;
  private final Column timeColumn;
  private final Grid fundsGrid;
  private final Button portholeButton;
  private final Button closeButton;
  private final String pauseButtonId;
  private Runnable closeAction;
  private TradingWorkstationHeaderLayoutV1.SlotV1 hoveredSlot =
      TradingWorkstationHeaderLayoutV1.SlotV1.NONE;

  /** 使用 0.10.0 命令栏几何创建共享 retained 树。 */
  public TradingWorkstationHeaderViewV1(int width, int height, Content content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("header width and height must be positive");
    }
    Content checked = Objects.requireNonNull(content, "content");
    this.width = width;
    this.height = height;
    Navigation source = checked.navigation;
    navigationItemCount = source.primaryItems().size();
    navigationItemWidth = navigationItemWidth(source.primaryItems());
    TradingWorkstationHeaderLayoutV1 header = layout();
    UiTheme theme = UiTheme.defaults();
    UiTheme.Colors colors = theme.colors();
    this.closeAction = checked.closeAction;
    UiProductionDataChainV1.bindField(this, "workspace.header");
    UiProductionDataChainV1.bindField(this, "workspace.navigation");

    navigationView =
        new TradingNavigationViewV1(
            Math.max(1, Math.round(header.navigation().width())),
            Math.max(1, Math.round(header.navigation().height())),
            source.primaryItems());
    sectorBreadthView = new SectorBreadthTableViewV1(source.sectorBreadthEntries());
    tradeDirectorButton = placeholderButton(source.tradeDirectorItem(), colors);
    indexButton = placeholderButton(source.indexItem(), colors);
    portholeButton = actionButton(source.portholeItem(), colors, Button.ContourV1.SPACECRAFT);

    clockDate =
        new Text(
            UiStyle.of().fillWidth(true).withWeight(1f),
            checked.clockDate,
            CLOCK_DATE_STYLE,
            colors.mutedText(),
            1f);
    clockTime =
        new Text(
            UiStyle.of().fillWidth(true).withWeight(1f),
            checked.clockTime,
            CLOCK_TIME_STYLE,
            colors.text(),
            1f);
    fundsText = new Text[8];
    List<UiNode> fundsNodes = new ArrayList<UiNode>(10);
    for (int index = 0; index < checked.fundsMetrics.size(); index++) {
      FundsMetricV1 metric = checked.fundsMetrics.get(index);
      Text label =
          new Text(
              UiStyle.of().fillWidth(true).fillHeight(true),
              metric.label(),
              METRIC_LABEL_STYLE,
              colors.mutedText(),
              1f);
      Text value =
          new Text(
              UiStyle.of().fillWidth(true).fillHeight(true),
              metric.value(),
              METRIC_VALUE_STYLE,
              colors.text(),
              1f);
      fundsText[index * 2] = label;
      fundsText[index * 2 + 1] = value;
      fundsNodes.add(label);
      fundsNodes.add(value);
      if ((index & 1) == 0) {
        fundsNodes.add(
            new Text(
                UiStyle.of().fillWidth(true).fillHeight(true),
                "",
                METRIC_LABEL_STYLE,
                colors.text(),
                0f));
      }
    }
    closeButton =
        new Button(
            UiStyle.of().padding(4),
            checked.closeLabel,
            CONTROL_LABEL_STYLE.alignment(UiTextAlignment.CENTER),
            colors.mutedText(),
            colors.inkFor(colors.primaryAction()),
            button -> {
              closeAction.run();
              return true;
            },
            true);
    closeButton.setContour(Button.ContourV1.SPACECRAFT);
    UiProductionDataChainV1.bindControl(closeButton, "shell.close");
    pauseButtonId =
        source.indexItem() != null && "campaign_pause".equals(source.indexItem().id())
            ? source.indexItem().id()
            : null;

    timeColumn =
        new Column(UiStyle.of().fillWidth(true).fillHeight(true).gap(0), clockDate, clockTime);
    // 资金卡由外层装甲安全区统一扣边，Grid 本身不再重复加 padding；两行权重均分后，
    // 标签与数值分别在各自行槽内垂直居中，装甲底边比顶边厚也不会挤掉第二行。
    fundsGrid =
        new Grid(
            UiStyle.of().fillWidth(true).fillHeight(true).gap(2),
            java.util.Arrays.asList(
                GridTrack.weight(1.00f).min(70),
                GridTrack.weight(0.90f).min(70),
                GridTrack.fixed(8),
                GridTrack.weight(1.30f).min(92),
                GridTrack.weight(1.00f).min(70)),
            java.util.Arrays.asList(GridTrack.weight(1f), GridTrack.weight(1f)),
            fundsNodes.toArray(new UiNode[0]));

    addChild(navigationView);
    addChild(sectorBreadthView);
    if (tradeDirectorButton != null) {
      addChild(tradeDirectorButton);
    }
    if (indexButton != null) {
      addChild(indexButton);
    }
    addChild(timeColumn);
    addChild(fundsGrid);
    if (portholeButton != null) {
      addChild(portholeButton);
    }
    addChild(closeButton);
  }

  /** 原地更新时钟、资金和关闭文案；节点树与导航焦点保持稳定。 */
  public void setContent(Content content) {
    Content checked = Objects.requireNonNull(content, "content");
    clockDate.setText(checked.clockDate);
    clockTime.setText(checked.clockTime);
    for (int index = 0; index < checked.fundsMetrics.size(); index++) {
      FundsMetricV1 metric = checked.fundsMetrics.get(index);
      fundsText[index * 2].setText(metric.label());
      fundsText[index * 2 + 1].setText(metric.value());
    }
    closeButton.setLabel(checked.closeLabel);
    closeAction = checked.closeAction;
    invalidateLayout();
  }

  /** 仅行业快照变化时替换单元格，不重建导航或输入焦点。 */
  public void setSectorBreadthEntries(List<SectorBreadthTableViewV1.EntryV1> entries) {
    sectorBreadthView.setEntries(entries);
    invalidateLayout();
  }

  /** 兼容旧暂停刷新；当前 0.10.0 命令栏不含暂停项时调用保持无操作。 */
  public void setPauseControl(String label, boolean paused) {
    if (pauseButtonId == null) {
      return;
    }
    navigationView.setButtonLabel(pauseButtonId, Objects.requireNonNull(label, "label"));
    navigationView.button(pauseButtonId).setSelected(paused);
  }

  public TradingNavigationViewV1 navigationView() {
    return navigationView;
  }

  public SectorBreadthTableViewV1 sectorBreadthView() {
    return sectorBreadthView;
  }

  public Button tradeDirectorButton() {
    return tradeDirectorButton;
  }

  public Button indexButton() {
    return indexButton;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The view owns the porthole button and the UI root intentionally registers it.")
  public Button portholeButton() {
    return portholeButton;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the close button and the UI root intentionally registers it.")
  public Button closeButton() {
    return closeButton;
  }

  /** 当前尺寸下与绘制、测量和命中共用的只读几何。 */
  public TradingWorkstationHeaderLayoutV1 headerLayout() {
    return layout();
  }

  /** 更新命令栏 hover 槽位；底板与内容使用同一坐标而不改子节点边界。 */
  public boolean setHoveredSlot(TradingWorkstationHeaderLayoutV1.SlotV1 slot) {
    TradingWorkstationHeaderLayoutV1.SlotV1 next = Objects.requireNonNull(slot, "slot");
    if (hoveredSlot == next) {
      return false;
    }
    hoveredSlot = next;
    invalidateLayout();
    return true;
  }

  @Override
  public void paint(UiRenderContext context) {
    paintHeaderSurfaces(context);
    super.paint(context);
    paintHeaderAccents(context);
  }

  /**
   * 绘制行业、时间与资金卡片本体。
   *
   * <p>导航槽由 TradingNavigationView 自绘，舷窗/关闭由独立 Button 自绘，预留入口由禁用 Button
   * 自绘；这里只补余下三块共享圆角表面，避免生产壳层与离线预览各自维护一套卡片。
   */
  private void paintHeaderSurfaces(UiRenderContext context) {
    UiTheme.Colors colors = context.theme().colors();
    TradingWorkstationHeaderLayoutV1 header = layout();
    paintHeaderCard(context, header.ticker(), colors);
    paintHeaderCard(context, header.time(), colors);
    paintHeaderCard(context, header.account(), colors);
  }

  private static void paintHeaderCard(
      UiRenderContext context, TradingWorkstationLayoutV1.Bounds bounds, UiTheme.Colors colors) {
    UiRect rect = UiRect.hostBounds(bounds.x(), bounds.y(), bounds.width(), bounds.height());
    float radius = TradingWorkstationChromeV1.HEADER_CARD_RADIUS;
    // 命令栏资金、时间与行业卡都属于实体组件：预合成面层后使用同一三层装甲板，
    // 让浅色边缘保持冷青外沿和银蓝倒角，而不是白底外挂一条 1px 灰蓝线。
    UiRoundedGlassPaintV1.fillPanel(
        context, rect, colors.surfaceAlternate(), 1f, radius, colors.border(), 0.08f);
  }

  private void paintHeaderAccents(UiRenderContext context) {
    if (hoveredSlot == TradingWorkstationHeaderLayoutV1.SlotV1.NONE) {
      return;
    }
    TradingWorkstationHeaderLayoutV1 header = layout();
    TradingWorkstationLayoutV1.Bounds bounds;
    switch (hoveredSlot) {
      case NAVIGATION:
        bounds = header.navigation();
        break;
      case TICKER:
        bounds = header.ticker();
        break;
      case TRADE_DIRECTOR:
        bounds = header.tradeDirector();
        break;
      case INDEX:
        bounds = header.index();
        break;
      case TIME:
        bounds = header.time();
        break;
      case ACCOUNT:
        bounds = header.account();
        break;
      case PORTHOLE:
        bounds = header.porthole();
        break;
      case CLOSE:
        bounds = header.close();
        break;
      default:
        return;
    }
    UiTheme.Colors colors = context.theme().colors();
    paintGlassSlotAccents(
        context,
        bounds,
        colors.focus(),
        0.92f,
        hoveredSlot == TradingWorkstationHeaderLayoutV1.SlotV1.PORTHOLE
            || hoveredSlot == TradingWorkstationHeaderLayoutV1.SlotV1.CLOSE);
  }

  private static void paintGlassSlotAccents(
      UiRenderContext context,
      TradingWorkstationLayoutV1.Bounds bounds,
      int primary,
      float opacity,
      boolean spacecraft) {
    if (bounds.width() < 40f || bounds.height() < 24f) {
      return;
    }
    float strength = Math.max(0f, Math.min(1f, opacity));
    UiRect glass = UiRect.hostBounds(bounds.x(), bounds.y(), bounds.width(), bounds.height());
    if (spacecraft) {
      // 舷窗/关闭按钮已自行绘制完整按钮装甲，外层悬停不再铺半透明面覆盖字形；
      // 只补一圈 2–3px 的透明中心实心环带强调命中槽位。
      UiRoundedGlassPaintV1.highlightArmorRim(
          context, glass, TradingWorkstationChromeV1.HEADER_CARD_RADIUS, primary, 0.72f * strength);
      return;
    }
    float radius =
        Math.max(
            1f,
            Math.min(
                TradingWorkstationChromeV1.HEADER_CARD_RADIUS,
                Math.min(glass.width(), glass.height()) * 0.5f));
    // 非按钮槽位沿用同一厚环带，不再铺半透明平底或调用 outlinePanel；
    // 悬停注意力只由完整实体环带承担，不追加会压住正文的短高光条。
    UiRoundedGlassPaintV1.highlightArmorRim(context, glass, radius, primary, 0.64f * strength);
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    TradingWorkstationHeaderLayoutV1 header = layout();
    measureSlot(navigationView, header.navigation(), context);
    measureRect(sectorBreadthView, cardContentBounds(header.ticker()), context);
    if (tradeDirectorButton != null) {
      measureSlot(tradeDirectorButton, header.tradeDirector(), context);
    }
    if (indexButton != null) {
      measureSlot(indexButton, header.index(), context);
    }
    measureRect(timeColumn, cardContentBounds(header.time()), context);
    measureRect(fundsGrid, cardContentBounds(header.account()), context);
    if (portholeButton != null) {
      measureSlot(portholeButton, header.porthole(), context);
    }
    measureSlot(closeButton, header.close(), context);
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, height);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    TradingWorkstationHeaderLayoutV1 header =
        TradingWorkstationHeaderLayoutV1.resolve(
            Math.max(1, Math.round(assignedBounds.width())),
            Math.max(1, Math.round(assignedBounds.height())),
            navigationItemWidth,
            navigationItemCount);
    layoutSlot(navigationView, header.navigation(), context);
    layoutRect(sectorBreadthView, cardContentBounds(header.ticker()), context);
    if (tradeDirectorButton != null) {
      layoutSlot(tradeDirectorButton, header.tradeDirector(), context);
    }
    if (indexButton != null) {
      layoutSlot(indexButton, header.index(), context);
    }
    layoutRect(timeColumn, cardContentBounds(header.time()), context);
    layoutRect(fundsGrid, cardContentBounds(header.account()), context);
    if (portholeButton != null) {
      layoutSlot(portholeButton, header.porthole(), context);
    }
    layoutSlot(closeButton, header.close(), context);
  }

  private TradingWorkstationHeaderLayoutV1 layout() {
    return TradingWorkstationHeaderLayoutV1.resolve(
        width, height, navigationItemWidth, navigationItemCount);
  }

  private Button placeholderButton(TradingNavigationViewV1.Item item, UiTheme.Colors colors) {
    if (item == null) {
      return null;
    }
    Button button =
        new Button(
            UiStyle.of().padding(4),
            item.label(),
            CONTROL_LABEL_STYLE.alignment(UiTextAlignment.CENTER),
            colors.mutedText(),
            colors.inkFor(colors.primaryAction()),
            ignored -> {
              item.activate();
              return true;
            },
            true);
    button.setContour(Button.ContourV1.SPACECRAFT);
    button.setEnabled(item.enabled());
    button.setSelected(item.selected());
    UiProductionDataChainV1.bindControl(button, item.id());
    return button;
  }

  private Button actionButton(
      TradingNavigationViewV1.Item item, UiTheme.Colors colors, Button.ContourV1 contour) {
    if (item == null) {
      return null;
    }
    Button button =
        new Button(
            UiStyle.of().padding(4),
            item.label(),
            CONTROL_LABEL_STYLE.alignment(UiTextAlignment.CENTER),
            colors.mutedText(),
            colors.inkFor(colors.primaryAction()),
            ignored -> {
              item.activate();
              return true;
            },
            true);
    button.setContour(contour);
    button.setEnabled(item.enabled());
    button.setSelected(item.selected());
    UiProductionDataChainV1.bindControl(button, item.id());
    return button;
  }

  private static float navigationItemWidth(List<TradingNavigationViewV1.Item> items) {
    int longest = 0;
    for (TradingNavigationViewV1.Item item : items) {
      longest = Math.max(longest, item.label().codePointCount(0, item.label().length()));
    }
    return longest > 4
        ? TradingWorkstationHeaderLayoutV1.NAVIGATION_ITEM_WIDTH_EN
        : TradingWorkstationHeaderLayoutV1.NAVIGATION_ITEM_WIDTH_ZH;
  }

  private static void measureSlot(
      UiNode node, TradingWorkstationLayoutV1.Bounds bounds, UiTextMeasureContext context) {
    node.measure(
        MeasureSpec.exactly(Math.max(1, Math.round(bounds.width()))),
        MeasureSpec.exactly(Math.max(1, Math.round(bounds.height()))),
        context);
  }

  /** 让卡片子节点按当前装甲高度扣边后的同一矩形测量；命中区仍保持父级完整卡片 bounds。 */
  private static void measureRect(UiNode node, UiRect bounds, UiTextMeasureContext context) {
    node.measure(
        MeasureSpec.exactly(Math.max(1, Math.round(bounds.width()))),
        MeasureSpec.exactly(Math.max(1, Math.round(bounds.height()))),
        context);
  }

  private static void layoutSlot(
      UiNode node, TradingWorkstationLayoutV1.Bounds bounds, UiTextMeasureContext context) {
    UiLayoutPass.layoutChild(
        node,
        UiRect.of(
            bounds.x(),
            bounds.y(),
            Math.max(1, Math.round(bounds.width())),
            Math.max(1, Math.round(bounds.height()))),
        context);
  }

  /** 将行业、时钟或资金内容放进 fillPanel 预留的安全区，视觉装甲仍由完整卡片边界绘制。 */
  private static void layoutRect(UiNode node, UiRect bounds, UiTextMeasureContext context) {
    UiLayoutPass.layoutChild(
        node,
        UiRect.of(
            bounds.x(),
            bounds.y(),
            Math.max(1, Math.round(bounds.width())),
            Math.max(1, Math.round(bounds.height()))),
        context);
  }

  private static UiRect cardContentBounds(TradingWorkstationLayoutV1.Bounds bounds) {
    return UiRoundedGlassPaintV1.panelTextSafeBounds(
        UiRect.of(bounds.x(), bounds.y(), bounds.width(), bounds.height()));
  }

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }
}
