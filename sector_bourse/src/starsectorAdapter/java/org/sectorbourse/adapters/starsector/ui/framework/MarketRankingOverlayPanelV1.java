/*
 * 职责：把当前行情筛选结果的板块或公司排行包装为可滚动 Modal 面板，行点击沿用原行情动作。
 * 数据流：不可变 MarketScreenerContentV1 的列定义与全量行输入共享 Table/ScrollView；选择回调先关闭浮层，
 *         再把真实行身份交回内容规格，确保行业下钻与公司检查器更新仍由同一会话入口执行。
 * 不变量：唯一滚动 owner 属于排行内容；关闭按钮与表格行均登记生产数据链；空结果不伪造占位行。
 * 边界：不读取业务快照、不计算排行、不决定默认页签或弹窗位置；宿主负责图层与焦点恢复。
 * 失败语义：非正尺寸、空关闭文案或空关闭动作在构造期拒绝；无行时只显示明确空状态并保留关闭入口。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;

/** 行情热力图按需调出的板块/公司排行 Modal 生产面板。 */
public final class MarketRankingOverlayPanelV1 extends UiContainer {
  private static final int PADDING = 12;
  private static final int HEADER_HEIGHT = 42;
  private static final int HEADER_GAP = 8;
  private static final int CLOSE_WIDTH = 84;
  private static final int CLOSE_HEIGHT = 28;
  private static final int SECTION_GAP = 10;

  private final int width;
  private final int height;
  private final Text title;
  private final Button closeButton;
  private final Text emptyText;
  private final ScrollView scrollView;
  private final Table table;
  private final List<UiNode> focusTargets;

  /** 运行时与预览共用的排行 Modal 宽度预算，保证六列公司表在常见 16:9 视口不挤成两行表头。 */
  public static int widthFor(float rootWidth) {
    return Math.round(
        Math.max(
            1f,
            Math.min(Math.max(1f, rootWidth), Math.min(880f, Math.max(680f, rootWidth - 160f)))));
  }

  /**
   * 运行时与预览共用的排行 Modal 高度预算。
   *
   * <p>行数较少时收缩到内容高度，避免板块排行只有十余行却留下大块空白；公司排行行数较多时 封顶到视口上限，余下内容完全交给内部唯一 ScrollView 滚动。
   */
  public static int heightFor(float rootHeight, int rowCount) {
    int boundedRows = Math.max(0, Math.min(10_000, rowCount));
    int desired =
        PADDING * 2
            + HEADER_HEIGHT
            + SECTION_GAP
            + TradingWorkstationMetricsV1.TABLE_HEADER_HEIGHT
            + boundedRows * TradingWorkstationMetricsV1.TABLE_ROW_HEIGHT
            + 12;
    int minimum = rowCount <= 2 ? 300 : 420;
    int maximum =
        Math.max(
            1,
            Math.round(
                Math.min(
                    Math.max(1f, rootHeight), Math.min(740f, Math.max(120f, rootHeight - 120f)))));
    int clampedMinimum = Math.min(minimum, maximum);
    return Math.min(maximum, Math.max(clampedMinimum, desired));
  }

  /**
   * 使用行情内容创建排行浮层。
   *
   * @param content 当前行情内容；列与行必须来自同一已提交快照投影
   * @param closeLabel 当前语言下的关闭按钮文案
   * @param closeAction 点击关闭按钮时清掉状态并刷新基础页的动作，必须幂等
   * @param beforeRowSelection 行选择前先清掉浮层状态但不主动刷新的动作，必须幂等
   */
  public MarketRankingOverlayPanelV1(
      int width,
      int height,
      MarketScreenerContentV1 content,
      String closeLabel,
      Runnable closeAction,
      Runnable beforeRowSelection) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("market ranking overlay requires positive size");
    }
    MarketScreenerContentV1 checked = Objects.requireNonNull(content, "content");
    Runnable close = Objects.requireNonNull(closeAction, "closeAction");
    Runnable dismissForSelection = Objects.requireNonNull(beforeRowSelection, "beforeRowSelection");
    String checkedCloseLabel = Objects.requireNonNull(closeLabel, "closeLabel").trim();
    if (checkedCloseLabel.isEmpty()) {
      throw new IllegalArgumentException("market ranking close label must not be blank");
    }
    this.width = width;
    this.height = height;
    UiProductionDataChainV1.bindField(this, "market.screener.rows");

    UiTheme.Colors colors = UiTheme.defaults().colors();
    title =
        new Text(
            UiStyle.of().fillWidth(true),
            checked.listTitle().trim().isEmpty() ? " " : checked.listTitle(),
            UiTextStyle.singleLine("insignia15LTaa", 18)
                .alignment(UiTextAlignment.LEFT)
                .wrap(true, 2)
                .ellipsize(false),
            colors.text(),
            1f);
    closeButton =
        new Button(
            UiStyle.fixed(CLOSE_WIDTH, CLOSE_HEIGHT),
            checkedCloseLabel,
            UiTextStyle.singleLine("insignia15LTaa", 14)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 1)
                .ellipsize(false),
            colors.text(),
            ignored -> {
              close.run();
              return true;
            });
    UiProductionDataChainV1.bindControl(closeButton, "@market-ranking-close");
    addChild(title);
    addChild(closeButton);

    Table.SelectionListener originalListener = checked.rowListener();
    Table.SelectionListener wrappedListener =
        originalListener == null
            ? null
            : (row, index) -> {
              // 行动作本身会触发一次基础页重建，因此这里只清 Modal 状态，避免先刷新一次再立刻重建。
              // 必须先清掉打开标志；否则原行情动作引起的同帧重建会把浮层再次挂回来。
              dismissForSelection.run();
              originalListener.selected(row, index);
            };
    Table createdTable =
        checked.columns().isEmpty() || checked.rows().isEmpty()
            ? null
            : MarketScreenerViewV1.createTable(checked, wrappedListener);
    if (createdTable == null) {
      table = null;
      scrollView = null;
      String message = checked.emptyMessage().trim();
      emptyText =
          new Text(
              UiStyle.of().fillWidth(true),
              message.isEmpty() ? " " : message,
              UiTextStyle.singleLine("default", 15).wrap(true, 6).ellipsize(false),
              colors.mutedText(),
              1f);
      addChild(emptyText);
    } else {
      table = createdTable;
      emptyText = null;
      scrollView = new ScrollView(UiStyle.of().fillWidth(true).fillHeight(true).padding(4), table);
      addChild(scrollView);
    }

    List<UiNode> targets = new ArrayList<UiNode>(2);
    targets.add(closeButton);
    if (scrollView != null) {
      targets.add(scrollView);
    }
    focusTargets = Collections.unmodifiableList(targets);
  }

  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  public Button closeButton() {
    return closeButton;
  }

  public Table table() {
    return table;
  }

  public ScrollView scrollView() {
    return scrollView;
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
    int innerX = Math.round(assignedBounds.x()) + PADDING;
    int innerY = Math.round(assignedBounds.y()) + PADDING;
    int innerWidth = Math.max(1, Math.round(assignedBounds.width()) - PADDING * 2);
    int innerHeight = Math.max(1, Math.round(assignedBounds.height()) - PADDING * 2);

    int closeX = innerX + Math.max(0, innerWidth - CLOSE_WIDTH);
    UiLayoutPass.layoutChild(
        closeButton, UiRect.of(closeX, innerY + 2, CLOSE_WIDTH, CLOSE_HEIGHT), context);
    int titleWidth = Math.max(1, innerWidth - CLOSE_WIDTH - HEADER_GAP * 2);
    UiLayoutPass.layoutChild(title, UiRect.of(innerX, innerY, titleWidth, HEADER_HEIGHT), context);

    int bodyY = innerY + HEADER_HEIGHT + SECTION_GAP;
    int bodyHeight = Math.max(0, innerY + innerHeight - bodyY);
    if (scrollView != null) {
      UiLayoutPass.layoutChild(
          scrollView,
          bodyHeight > 0 ? UiRect.of(innerX, bodyY, innerWidth, bodyHeight) : UiRect.EMPTY,
          context);
    } else {
      UiLayoutPass.layoutChild(
          emptyText,
          bodyHeight > 0
              ? UiRect.of(
                  innerX + 18, bodyY, Math.max(1, innerWidth - 36), Math.min(80, bodyHeight))
              : UiRect.EMPTY,
          context);
    }
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float radius = Math.max(10f, UiRoundedGlassPaintV1.modalRadius(context) - 4f);
    UiRoundedGlassPaintV1.fillPanel(context, bounds(), colors.surfaceAlternate(), 1f, radius);
    UiRoundedGlassPaintV1.outlinePanel(context, bounds(), colors.focus(), 0.78f, 1.2f, radius);
    UiRoundedGlassPaintV1.fill(
        context,
        UiRect.of(
            bounds().x() + radius,
            bounds().y() + 1.2f,
            Math.max(1f, bounds().width() - radius * 2f),
            1f),
        colors.surface(),
        0.52f,
        1f);
    UiRoundedGlassPaintV1.fill(
        context,
        UiRect.of(
            bounds().x() + PADDING,
            bounds().y() + PADDING + HEADER_HEIGHT + SECTION_GAP * 0.5f,
            Math.max(1f, bounds().width() - PADDING * 2f),
            1f),
        colors.border(),
        0.24f,
        1f);
    super.paint(context);
  }
}
