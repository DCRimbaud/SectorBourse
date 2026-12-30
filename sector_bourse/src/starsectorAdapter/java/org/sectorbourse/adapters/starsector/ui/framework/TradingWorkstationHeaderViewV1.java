/*
 * 职责：把单行命令栏的导航工作区入口、时间、账户/风险和关闭组合为同一 retained 树。
 * 输入/输出：四段槽位内容输出可复用 HeaderView，运行时 GL 与离屏 Java2D 只替换 UiRenderContext。
 * 不变量：导航内嵌于 header 导航槽；子节点不越过各自圆角玻璃槽；动态刷新不重建导航节点。
 * 边界：不绘制行外面板、不读取运行时快照、不发起交易；动作只由真实 Button 激活。
 * 失败语义：非法宽高、空导航或缺失文案立即拒绝；按钮动作必须显式提供。
 * 最近修改：2026-12-15。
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

/** 单行命令栏共享组件树；品牌只在入场层出现，不再占用持久槽位。 */
public final class TradingWorkstationHeaderViewV1 extends UiContainer {
  /** 命令栏内嵌导航的稳定配置；工作区切换时随整个 header 一起重建。 */
  public static final class Navigation {
    private final List<TradingNavigationViewV1.Item> primaryItems;
    private final TradingNavigationViewV1.Item diagnosticsItem;
    private final TradingNavigationViewV1.Item inspectorItem;
    private final TradingNavigationViewV1.Item pauseItem;
    private final String status;
    private final List<SectorBreadthTableViewV1.EntryV1> sectorBreadthEntries;

    public Navigation(
        List<TradingNavigationViewV1.Item> primaryItems,
        TradingNavigationViewV1.Item diagnosticsItem,
        TradingNavigationViewV1.Item inspectorItem,
        TradingNavigationViewV1.Item pauseItem,
        String status) {
      this(
          primaryItems,
          diagnosticsItem,
          inspectorItem,
          pauseItem,
          status,
          Collections.<SectorBreadthTableViewV1.EntryV1>emptyList());
    }

    public Navigation(
        List<TradingNavigationViewV1.Item> primaryItems,
        TradingNavigationViewV1.Item diagnosticsItem,
        TradingNavigationViewV1.Item inspectorItem,
        TradingNavigationViewV1.Item pauseItem,
        List<SectorBreadthTableViewV1.EntryV1> sectorBreadthEntries) {
      this(primaryItems, diagnosticsItem, inspectorItem, pauseItem, "", sectorBreadthEntries);
    }

    private Navigation(
        List<TradingNavigationViewV1.Item> primaryItems,
        TradingNavigationViewV1.Item diagnosticsItem,
        TradingNavigationViewV1.Item inspectorItem,
        TradingNavigationViewV1.Item pauseItem,
        String status,
        List<SectorBreadthTableViewV1.EntryV1> sectorBreadthEntries) {
      Objects.requireNonNull(primaryItems, "primaryItems");
      if (primaryItems.isEmpty()) {
        throw new IllegalArgumentException("primaryItems must not be empty");
      }
      this.primaryItems =
          Collections.unmodifiableList(new ArrayList<TradingNavigationViewV1.Item>(primaryItems));
      this.diagnosticsItem = diagnosticsItem;
      this.inspectorItem = inspectorItem;
      this.pauseItem = pauseItem;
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

    public TradingNavigationViewV1.Item diagnosticsItem() {
      return diagnosticsItem;
    }

    public TradingNavigationViewV1.Item inspectorItem() {
      return inspectorItem;
    }

    public TradingNavigationViewV1.Item pauseItem() {
      return pauseItem;
    }

    public String status() {
      return status;
    }

    public List<SectorBreadthTableViewV1.EntryV1> sectorBreadthEntries() {
      return sectorBreadthEntries;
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

  /** 资金栏单个“标签 + 数值”单元；按行优先顺序排列为两行四列。 */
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

  private static final String UI_FONT = "insignia15LTaa";
  private static final UiTextStyle LINE = UiTextStyle.singleLine(UI_FONT, 18).ellipsize(true);
  private static final UiTextStyle VALUE_LINE =
      UiTextStyle.singleLine(UI_FONT, 18).alignment(UiTextAlignment.RIGHT).ellipsize(true);
  private static final UiTextStyle CENTERED =
      UiTextStyle.singleLine(UI_FONT, 18).alignment(UiTextAlignment.CENTER).ellipsize(true);

  private final int width;
  private final int height;
  private final TradingNavigationViewV1 navigationView;
  private final Text clockDate;
  private final Text clockTime;
  private final Text[] fundsText;
  private final Button closeButton;
  private final String pauseButtonId;
  private Runnable closeAction;
  private TradingWorkstationHeaderLayoutV1.SlotV1 hoveredSlot =
      TradingWorkstationHeaderLayoutV1.SlotV1.NONE;

  /** 使用冻结单行槽位几何创建共享命令栏组件树。 */
  public TradingWorkstationHeaderViewV1(int width, int height, Content content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("header width and height must be positive");
    }
    Content checked = Objects.requireNonNull(content, "content");
    this.width = width;
    this.height = height;
    UiProductionDataChainV1.bindField(this, "workspace.header");
    UiProductionDataChainV1.bindField(this, "workspace.inspector");
    UiProductionDataChainV1.bindField(this, "workspace.campaign_pause");
    TradingWorkstationHeaderLayoutV1 header =
        TradingWorkstationHeaderLayoutV1.resolve(width, height);
    UiTheme theme = UiTheme.defaults();
    this.closeAction = checked.closeAction;

    Navigation navigation = checked.navigation;
    // 仅真正的暂停控件允许随时钟刷新标签；未来占位按钮不得被 setPauseControl 改写。
    pauseButtonId =
        navigation.pauseItem() == null || !"campaign_pause".equals(navigation.pauseItem().id())
            ? null
            : navigation.pauseItem().id();
    int navigationWidth = Math.max(1, Math.round(header.navigation().width()));
    int navigationHeight = Math.max(1, Math.round(header.navigation().height()));
    navigationView =
        navigation.sectorBreadthEntries().isEmpty()
            ? new TradingNavigationViewV1(
                navigationWidth,
                navigationHeight,
                navigation.primaryItems(),
                navigation.diagnosticsItem(),
                navigation.inspectorItem(),
                navigation.pauseItem(),
                navigation.status())
            : new TradingNavigationViewV1(
                navigationWidth,
                navigationHeight,
                navigation.primaryItems(),
                navigation.diagnosticsItem(),
                navigation.inspectorItem(),
                navigation.pauseItem(),
                navigation.sectorBreadthEntries());
    clockDate =
        new Text(UiStyle.of().fillWidth(true), checked.clockDate, LINE, theme.colors().text(), 1f);
    clockTime =
        new Text(
            UiStyle.of().fillWidth(true),
            checked.clockTime,
            LINE.alignment(UiTextAlignment.LEFT),
            theme.colors().text(),
            1f);
    fundsText = new Text[8];
    List<UiNode> fundsNodes = new ArrayList<UiNode>(fundsText.length);
    for (int index = 0; index < checked.fundsMetrics.size(); index++) {
      FundsMetricV1 metric = checked.fundsMetrics.get(index);
      Text label =
          new Text(UiStyle.of().fillWidth(true), metric.label(), LINE, theme.colors().text(), 1f);
      Text value =
          new Text(
              UiStyle.of().fillWidth(true), metric.value(), VALUE_LINE, theme.colors().text(), 1f);
      fundsText[index * 2] = label;
      fundsText[index * 2 + 1] = value;
      fundsNodes.add(label);
      fundsNodes.add(value);
      if ((index & 1) == 0) {
        // 每行两项资金指标：用固定空白列隔开第一项数值与第二项标签。不能放大 Grid 的
        // 统一间距，因为那会同时压缩两行文字高度，最终被 viewport evidence 判为纵向截断。
        fundsNodes.add(
            new Text(
                UiStyle.of().fillWidth(true).fillHeight(true),
                "",
                LINE,
                theme.colors().text(),
                0f));
      }
    }
    closeButton =
        new Button(
            UiStyle.of().padding(4),
            checked.closeLabel,
            CENTERED,
            theme.colors().text(),
            button -> {
              closeAction.run();
              return true;
            },
            false);
    UiProductionDataChainV1.bindControl(closeButton, "shell.close");

    Column timeColumn = new Column(UiStyle.of().padding(2).gap(0), clockDate, clockTime);
    // 资金格按“标签、数值、固定间隔离、标签、数值”行优先排布。列宽必须同时容纳英文最长的
    // Cash balance / Avail. margin 与金额；旧列宽把权重压在首列、值列过窄且没有组间隔，
    // 英文实机渲染时会让数值与下一标签视觉粘连。
    Grid fundsGrid =
        new Grid(
            UiStyle.of().fillWidth(true).fillHeight(true).padding(2).gap(2),
            java.util.Arrays.asList(
                GridTrack.weight(1.00f).min(70),
                GridTrack.weight(1.00f).min(66),
                GridTrack.fixed(8),
                GridTrack.weight(1.22f).min(86),
                GridTrack.weight(1.00f).min(66)),
            java.util.Arrays.asList(GridTrack.weight(1f), GridTrack.weight(1f)),
            fundsNodes.toArray(new UiNode[0]));
    addChild(navigationView);
    addChild(timeColumn);
    addChild(fundsGrid);
    addChild(closeButton);
  }

  /**
   * 更新动态文本和暂停按钮标签；导航按钮身份、焦点和几何保持稳定。
   *
   * <p>工作区切换会重建整个 header；日常时钟、账户、行情和暂停状态刷新不得移除或重挂导航按钮。
   */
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

  /** 原地更新暂停/继续按钮标签与选中态，不重建导航节点或丢失焦点。 */
  public void setPauseControl(String label, boolean paused) {
    if (pauseButtonId == null) {
      return;
    }
    navigationView.setButtonLabel(pauseButtonId, Objects.requireNonNull(label, "label"));
    navigationView.button(pauseButtonId).setSelected(paused);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The header owns the navigation subtree and callers register its retained focus.")
  public TradingNavigationViewV1 navigationView() {
    return navigationView;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the close button and the UI root intentionally registers it.")
  public Button closeButton() {
    return closeButton;
  }

  /** 更新命令栏 hover 槽位；底板与内容使用同一 1px 抬升状态。 */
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
    super.paint(context);
    paintHeaderAccents(context);
  }

  private void paintHeaderAccents(UiRenderContext context) {
    if (hoveredSlot == TradingWorkstationHeaderLayoutV1.SlotV1.NONE) {
      return;
    }
    TradingWorkstationHeaderLayoutV1 segments =
        TradingWorkstationHeaderLayoutV1.resolve(width, height);
    UiTheme.Colors colors = context.theme().colors();
    TradingWorkstationLayoutV1.Bounds hovered =
        hoveredSlot == TradingWorkstationHeaderLayoutV1.SlotV1.NAVIGATION
            ? segments.navigation()
            : hoveredSlot == TradingWorkstationHeaderLayoutV1.SlotV1.TIME
                ? segments.time()
                : hoveredSlot == TradingWorkstationHeaderLayoutV1.SlotV1.ACCOUNT
                    ? segments.account()
                    : segments.close();
    paintGlassSlotAccents(context, hovered, colors.focus(), colors.info(), colors.warning(), 0.92f);
  }

  private static void paintGlassSlotAccents(
      UiRenderContext context,
      TradingWorkstationLayoutV1.Bounds bounds,
      int primary,
      int secondary,
      int warm,
      float opacity) {
    if (bounds.width() < 40f || bounds.height() < 24f) {
      return;
    }
    float strength = Math.max(0f, Math.min(1f, opacity));
    float inset = Math.min(0.75f, Math.min(bounds.width(), bounds.height()) * 0.2f);
    UiRect glass =
        UiRect.of(
            bounds.x() + inset,
            bounds.y() + inset,
            Math.max(1f, bounds.width() - inset * 2f),
            Math.max(1f, bounds.height() - inset * 2f));
    float radius =
        Math.max(
            1f,
            Math.min(
                TradingWorkstationChromeV1.HEADER_RADIUS - inset,
                Math.min(glass.width(), glass.height()) * 0.5f));
    UiRoundedGlassPaintV1.fillPanel(context, glass, primary, 0.05f, radius);
    UiRoundedGlassPaintV1.outlinePanel(context, glass, primary, 0.58f, 1.15f, radius);
    float highlightInset = 1.35f;
    UiRect highlight =
        UiRect.of(
            glass.x() + highlightInset,
            glass.y() + highlightInset,
            Math.max(1f, glass.width() - highlightInset * 2f),
            Math.max(1f, glass.height() - highlightInset * 2f));
    UiRoundedGlassPaintV1.outlinePanel(
        context, highlight, 0xffffffff, 0.46f, 0.95f, Math.max(1f, radius - highlightInset));
    UiRoundedGlassPaintV1.paintGlassSheen(
        context, glass, primary, secondary, warm, strength * 0.72f, radius);
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    TradingWorkstationHeaderLayoutV1 header =
        TradingWorkstationHeaderLayoutV1.resolve(width, height);
    measureSlot(navigationView, safeHeaderContent(header.navigation()), context);
    measureSlot(children().get(1), safeHeaderContent(header.time()), context);
    measureSlot(children().get(2), safeHeaderContent(header.account()), context);
    measureSlot(closeButton, safeHeaderContent(header.close()), context);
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
            Math.max(1, Math.round(assignedBounds.height())));
    layoutSlot(navigationView, safeHeaderContent(header.navigation()), context);
    layoutSlot(children().get(1), safeHeaderContent(header.time()), context);
    layoutSlot(children().get(2), safeHeaderContent(header.account()), context);
    layoutSlot(closeButton, safeHeaderContent(header.close()), context);
  }

  private static TradingWorkstationLayoutV1.Bounds safeHeaderContent(
      TradingWorkstationLayoutV1.Bounds slot) {
    float side =
        Math.min(slot.width() * 0.18f, TradingWorkstationHeaderLayoutV1.CONTENT_SIDE_INSET);
    return TradingWorkstationLayoutV1.Bounds.overlay(
        slot.x() + side,
        slot.y(),
        Math.max(1f, slot.width() - side * 2f),
        Math.max(1f, slot.height()));
  }

  private static void measureSlot(
      UiNode node, TradingWorkstationLayoutV1.Bounds bounds, UiTextMeasureContext context) {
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

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }
}
