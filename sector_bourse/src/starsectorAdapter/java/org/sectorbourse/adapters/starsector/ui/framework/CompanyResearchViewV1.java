/*
 * 职责：把公司页签、唯一正文滚动区、表格和分页动作组合成一棵共享 retained 组件树。
 * 输入/输出：不可变公司正文规格输出版本化页签、可滚动正文和可选底部 pager。
 * 不变量：页签固定在顶部；正文只有一个 ScrollView owner；内容不越过自身 cell 或视口。
 * 边界：不读取市场或存档，不构造业务文字，不执行交易；选择与翻页只调用注入动作。
 * 失败语义：负数尺寸、非法选中项或内容块类型不符在构造期拒绝。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;

/** 公司研究页运行时和 Java2D 示意共同消费的 retained 页面。 */
public final class CompanyResearchViewV1 extends UiContainer {
  private static final int TAB_HEIGHT = 34;
  private static final int TAB_GAP = 2;
  private static final int CONTENT_PADDING = 6;
  private static final int PAGER_HEIGHT = 30;
  private static final int PAGER_BUTTON_WIDTH = 78;
  private static final int PAGER_BUTTON_HEIGHT = 20;
  private static final int PAGER_SIDE_PADDING = 6;
  private static final int PAGER_STATUS_GAP = 8;

  private final int width;
  private final int height;
  private final Tabs tabs;
  private final ScrollView scrollView;
  private final UiNode bodyView;
  private final List<CompanyResearchContentV1.BlockV1> contentBlocks;
  private final CompanyOverviewViewV1 overviewView;
  private final CompanyBreakdownViewV1 breakdownView;
  private final CompanyNewsBoardViewV1 newsBoardView;
  private final boolean legacyPortholeOwner;
  private final Button previousButton;
  private final Text pagerStatus;
  private final Button nextButton;
  private final CompanyResearchContentV1.PagerV1 pager;

  /** 使用已格式化内容构建完整公司正文树。 */
  public CompanyResearchViewV1(
      int width, int height, CompanyResearchContentV1 content, Tabs.SelectionListener listener) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("company research view requires positive size");
    }
    CompanyResearchContentV1 checkedContent = Objects.requireNonNull(content, "content");
    Objects.requireNonNull(listener, "listener");
    this.width = width;
    this.height = height;
    this.pager = checkedContent.pager();
    contentBlocks = checkedContent.blocks();
    UiProductionDataChainV1.bindField(this, "company.research.content");
    UiProductionDataChainV1.bindField(this, "company.research.page");
    UiProductionDataChainV1.bindField(this, "company.research.total_pages");
    tabs =
        new Tabs(
            UiStyle.of().height(TAB_HEIGHT).padding(4),
            checkedContent.tabLabels(),
            UiTextStyle.singleLine("insignia15LTaa", 17)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 2)
                .ellipsize(false),
            UiTheme.defaults().colors().text(),
            UiTheme.defaults().colors().mutedText(),
            checkedContent.selectedIndex(),
            listener);
    UiProductionDataChainV1.bindControl(tabs, "@company-research-tab");
    int footerHeight = pager == null ? 0 : PAGER_HEIGHT;
    int bodyHeight = Math.max(1, height - TAB_HEIGHT - TAB_GAP - footerHeight);
    int bodyWidth = Math.max(1, width - CONTENT_PADDING * 2);
    // ScrollView 将上下 padding 同时计入 contentHeight 与 viewport 内缩；多保留一份
    // padding 才能让完整可见的仪表盘不因 12px 差额常驻无意义的纵向滚动条。
    int innerDashboardHeight = Math.max(1, bodyHeight - CONTENT_PADDING * 4);
    CompanyResearchContentV1.OverviewBlockV1 overviewBlock =
        singleBlock(checkedContent, CompanyResearchContentV1.OverviewBlockV1.class);
    CompanyResearchContentV1.BreakdownBlockV1 breakdownBlock =
        singleBlock(checkedContent, CompanyResearchContentV1.BreakdownBlockV1.class);
    CompanyResearchContentV1.NewsBoardBlockV1 newsBoardBlock =
        singleBlock(checkedContent, CompanyResearchContentV1.NewsBoardBlockV1.class);
    if (overviewBlock != null) {
      overviewView = new CompanyOverviewViewV1(bodyWidth, innerDashboardHeight, overviewBlock);
      breakdownView = null;
      newsBoardView = null;
      scrollView =
          new ScrollView(
              UiStyle.of().fillWidth(true).fillHeight(true).padding(CONTENT_PADDING), overviewView);
      bodyView = scrollView;
      legacyPortholeOwner = false;
    } else if (breakdownBlock != null) {
      overviewView = null;
      breakdownView = new CompanyBreakdownViewV1(bodyWidth, innerDashboardHeight, breakdownBlock);
      newsBoardView = null;
      scrollView =
          new ScrollView(
              UiStyle.of().fillWidth(true).fillHeight(true).padding(CONTENT_PADDING),
              breakdownView);
      bodyView = scrollView;
      legacyPortholeOwner = false;
    } else if (newsBoardBlock != null) {
      overviewView = null;
      breakdownView = null;
      newsBoardView = new CompanyNewsBoardViewV1(width, bodyHeight, newsBoardBlock);
      scrollView = newsBoardView.scrollView();
      bodyView = newsBoardView;
      legacyPortholeOwner = false;
    } else {
      overviewView = null;
      breakdownView = null;
      newsBoardView = null;
      Column body = new Column(UiStyle.of().fillWidth(true).padding(12).gap(10));
      for (CompanyResearchContentV1.BlockV1 block : checkedContent.blocks()) {
        addLegacyBlock(body, block);
      }
      scrollView =
          new ScrollView(
              UiStyle.of().fillWidth(true).fillHeight(true).padding(CONTENT_PADDING), body);
      bodyView = scrollView;
      legacyPortholeOwner = true;
    }
    addChild(tabs);
    addChild(bodyView);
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
      UiProductionDataChainV1.bindControl(previousButton, "@company-news-previous");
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
              UiTheme.defaults().colors().focus(),
              ignored -> {
                pager.nextAction().run();
                return true;
              });
      nextButton.setEnabled(pager.nextEnabled());
      UiProductionDataChainV1.bindControl(nextButton, "@company-news-next");
      addChild(previousButton);
      addChild(pagerStatus);
      addChild(nextButton);
    }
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

  /** 返回当前内容里与 rowId 对应的同一张新闻卡片，供宿主打开详情而不复制业务数据。 */
  public Optional<CompanyResearchContentV1.NewsCardV1> findNewsCard(String rowId) {
    if (rowId == null || rowId.trim().isEmpty()) {
      return Optional.empty();
    }
    String checked = rowId.trim();
    for (CompanyResearchContentV1.BlockV1 block : contentBlocks) {
      if (block instanceof CompanyResearchContentV1.OverviewBlockV1) {
        Optional<CompanyResearchContentV1.NewsCardV1> found =
            findNewsCard(
                ((CompanyResearchContentV1.OverviewBlockV1) block).news().cards(), checked);
        if (found.isPresent()) {
          return found;
        }
      } else if (block instanceof CompanyResearchContentV1.NewsFeedBlockV1) {
        Optional<CompanyResearchContentV1.NewsCardV1> found =
            findNewsCard(((CompanyResearchContentV1.NewsFeedBlockV1) block).cards(), checked);
        if (found.isPresent()) {
          return found;
        }
      } else if (block instanceof CompanyResearchContentV1.NewsBoardBlockV1) {
        Optional<CompanyResearchContentV1.NewsCardV1> found =
            findNewsCard(((CompanyResearchContentV1.NewsBoardBlockV1) block).cards(), checked);
        if (found.isPresent()) {
          return found;
        }
      }
    }
    return Optional.empty();
  }

  /**
   * 返回与 rowId 对应的可见新闻卡片触发按钮。
   *
   * <p>宿主打开详情 Modal 时把该按钮登记为 opener；UiRoot 在 ESC/关闭后即可把键盘焦点恢复 到用户刚才打开的那张卡片，而不是把焦点丢回页面根节点。
   */
  public Optional<Button> newsActionButton(String rowId) {
    if (rowId == null || rowId.trim().isEmpty()) {
      return Optional.empty();
    }
    String checked = rowId.trim();
    if (overviewView != null) {
      Button trigger = overviewView.newsActionButtonForRow(checked);
      if (trigger != null) {
        return Optional.of(trigger);
      }
    }
    if (newsBoardView != null) {
      Button trigger = newsBoardView.actionButtonForRow(checked);
      if (trigger != null) {
        return Optional.of(trigger);
      }
    }
    return Optional.empty();
  }

  /**
   * 返回由真实正文测量结果决定的底部剩余观察窗；正文填满滚动视口或剩余不足时为空矩形。
   *
   * <p>预览和运行时都读取这同一份局部几何，不各自写死坐标。正文高度来自 ScrollView 的真实测量结果，舷窗在共享安全边距内吃满剩余宽高；
   * 非传统正文所有者、尚未布局或正文填满视口时返回空矩形，宿主不会残留旧开口。
   */
  public UiRect portholeBounds() {
    if (!legacyPortholeOwner || scrollView == null) {
      // 仪表盘、经营资产和资讯面板由各自 retained 子视图管理布局，不能在这里额外挖孔覆盖它们的卡片边界。
      return UiRect.EMPTY;
    }
    UiRect viewport = scrollView.contentViewport();
    if (!viewport.isPositive()) {
      // 首轮布局前视口可能为零尺寸；fail-closed 返回空，等布局完成后再由宿主读取真实开口。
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
    // 共享几何负责扣除正文底部、安全边距和最小可见高度；null 表示当前内容已填满或空间不足，直接按无舷窗处理。
    return remaining == null
        ? UiRect.EMPTY
        : UiRect.of(remaining.x(), remaining.y(), remaining.width(), remaining.height());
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

  /** 返回应按 Tab 顺序注册的焦点目标。 */
  public List<UiNode> focusTargets() {
    List<UiNode> result = new ArrayList<UiNode>();
    result.add(tabs);
    if (overviewView != null) {
      result.addAll(overviewView.focusTargets());
    }
    if (newsBoardView != null) {
      result.addAll(newsBoardView.focusTargets());
    } else if (scrollView != null) {
      result.add(scrollView);
    }
    if (previousButton != null) {
      result.add(previousButton);
      result.add(nextButton);
    }
    return Collections.unmodifiableList(result);
  }

  /** 与运行时和预览共用的资讯可见行预算。 */
  public static int newsPageCapacity(int viewportHeight) {
    int available = Math.max(0, viewportHeight - TAB_HEIGHT - PAGER_HEIGHT - 70);
    // 每张卡片固定为 118 高度、间距 8；列表自身可滚动，因此每页预算 6-12 张，
    // 既能覆盖常见 1080p 视口，也避免长期存档因每页只有三张而频繁翻页。
    return Math.max(6, Math.min(12, available / 126));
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
    UiLayoutPass.layoutChild(
        tabs,
        UiRect.of(0, 0, Math.max(1, Math.round(assignedBounds.width())), TAB_HEIGHT),
        context);
    int footerHeight = pager == null ? 0 : PAGER_HEIGHT;
    int scrollTop = TAB_HEIGHT + TAB_GAP;
    int scrollHeight = Math.max(0, Math.round(assignedBounds.height()) - scrollTop - footerHeight);
    if (scrollHeight <= 0) {
      UiLayoutPass.layoutChild(bodyView, UiRect.EMPTY, context);
    } else {
      UiLayoutPass.layoutChild(
          bodyView,
          UiRect.of(0, scrollTop, Math.max(1, Math.round(assignedBounds.width())), scrollHeight),
          context);
    }
    if (pager == null) {
      return;
    }
    int pagerY = Math.max(scrollTop, Math.round(assignedBounds.height()) - PAGER_BUTTON_HEIGHT - 5);
    int previousX = PAGER_SIDE_PADDING;
    int nextX =
        Math.max(
            previousX + PAGER_BUTTON_WIDTH + PAGER_STATUS_GAP,
            Math.round(assignedBounds.width()) - PAGER_SIDE_PADDING - PAGER_BUTTON_WIDTH);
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

  /**
   * 旧文字/表格内容仍走通用滚动列，供迁移期、空态和定向测试使用。
   *
   * <p>新的仪表盘、分栏明细和新闻页各自拥有明确的布局与滚动 owner，不能被塞回这条通用列， 否则会出现嵌套滚动、缺失焦点或预览/实机结构再次分叉。
   */
  private void addLegacyBlock(Column body, CompanyResearchContentV1.BlockV1 block) {
    if (block instanceof CompanyResearchContentV1.TextBlockV1) {
      addTextBlock(body, (CompanyResearchContentV1.TextBlockV1) block);
    } else if (block instanceof CompanyResearchContentV1.MetricsBlockV1) {
      addMetricsBlock(body, (CompanyResearchContentV1.MetricsBlockV1) block);
    } else if (block instanceof CompanyResearchContentV1.ProgressBlockV1) {
      addProgressBlock(body, (CompanyResearchContentV1.ProgressBlockV1) block);
    } else if (block instanceof CompanyResearchContentV1.TableBlockV1) {
      addTableBlock(body, (CompanyResearchContentV1.TableBlockV1) block);
    } else if (block instanceof CompanyResearchContentV1.SignalBalanceBlockV1) {
      body.addChild(
          new SignalBalanceViewV1(
              ((CompanyResearchContentV1.SignalBalanceBlockV1) block).content()));
    } else if (block instanceof CompanyResearchContentV1.NewsFeedBlockV1) {
      addNewsFeedBlock(body, (CompanyResearchContentV1.NewsFeedBlockV1) block);
    } else {
      throw new IllegalArgumentException("unsupported company research block");
    }
  }

  private static <T extends CompanyResearchContentV1.BlockV1> T singleBlock(
      CompanyResearchContentV1 content, Class<T> expected) {
    if (content.blocks().size() != 1 || !expected.isInstance(content.blocks().get(0))) {
      return null;
    }
    return expected.cast(content.blocks().get(0));
  }

  private static Optional<CompanyResearchContentV1.NewsCardV1> findNewsCard(
      List<CompanyResearchContentV1.NewsCardV1> cards, String rowId) {
    for (CompanyResearchContentV1.NewsCardV1 card : cards) {
      if (card.rowId().equals(rowId)) {
        return Optional.of(card);
      }
    }
    return Optional.empty();
  }

  private static void addTextBlock(Column body, CompanyResearchContentV1.TextBlockV1 block) {
    TextRole style = role(block.role());
    if (block.role() == CompanyResearchContentV1.TextRoleV1.SECTION && !body.children().isEmpty()) {
      body.addChild(
          new Surface(
              UiStyle.of().fillWidth(true).height(1),
              UiPaint.fill(UiTheme.defaults().colors().border()).opacity(0.24f)));
    }
    Text text =
        new Text(
            UiStyle.of().fillWidth(true),
            block.text(),
            style.textStyle,
            block.tone().argb(),
            1f,
            block.highlights());
    body.addChild(text);
  }

  private static void addTableBlock(Column body, CompanyResearchContentV1.TableBlockV1 block) {
    if (!block.title().isEmpty()) {
      Text title =
          new Text(
              UiStyle.of().fillWidth(true),
              block.title(),
              role(CompanyResearchContentV1.TextRoleV1.SECTION).textStyle,
              UiTheme.defaults().colors().mutedText(),
              1f);
      body.addChild(title);
    }
    List<Table.Column> columns = new ArrayList<Table.Column>(block.columns().size());
    for (CompanyResearchContentV1.ColumnV1 column : block.columns()) {
      columns.add(
          new Table.Column(
              column.header(),
              column.weight(),
              column.minimumWidth(),
              column.alignment(),
              column.semanticColor()));
    }
    List<Table.Row> rows = new ArrayList<Table.Row>(block.rows().size());
    for (CompanyResearchContentV1.RowV1 row : block.rows()) {
      rows.add(new Table.Row(row.rowId(), row.cells(), row.tone().argb()));
    }
    Table table =
        new Table(
            UiStyle.of().fillWidth(true),
            columns,
            rows,
            UiTextStyle.singleLine("default", 14).wrap(true, 4).ellipsize(false).lineGap(1),
            UiTheme.defaults().colors().mutedText(),
            UiTheme.defaults().colors().text(),
            29,
            6,
            28,
            null);
    body.addChild(table);
  }

  /**
   * 用共享 MetricStripViewV1 渲染公司顶部指标。
   *
   * <p>公司、订单和账户页共享同一个指标卡组件，避免预览里的卡片在实机中退化成连续文本。参考宽度来自 当前 retained 视图宽度，指标超过一行时由组件自身按真实字体和网格约束自然换行。
   */
  private void addMetricsBlock(Column body, CompanyResearchContentV1.MetricsBlockV1 block) {
    if (!block.title().isEmpty()) {
      body.addChild(
          new Text(
              UiStyle.of().fillWidth(true),
              block.title(),
              role(CompanyResearchContentV1.TextRoleV1.SECTION).textStyle,
              UiTheme.defaults().colors().mutedText(),
              1f));
    }
    List<MetricStripViewV1.MetricV1> metrics =
        new ArrayList<MetricStripViewV1.MetricV1>(block.metrics().size());
    for (CompanyResearchContentV1.MetricV1 metric : block.metrics()) {
      metrics.add(
          new MetricStripViewV1.MetricV1(
              metric.label(), metric.value(), metric.caption(), metric.tone().argb()));
    }
    body.addChild(new MetricStripViewV1(Math.max(1, width - 24), metrics));
  }

  /** 公司页进度块与账户风险块共用同一白底进度面板，不复制绘制规则。 */
  private void addProgressBlock(Column body, CompanyResearchContentV1.ProgressBlockV1 block) {
    body.addChild(new ProgressPanelViewV1(Math.max(1, width - 24), block.content()));
  }

  /**
   * 把新闻卡片组加入公司正文列。
   *
   * <p>每张卡片保持完整标题和正文；外层 ScrollView 负责纵向滚动，卡片不自行裁剪，也不把长文案 重新压缩成单行。调用方传入两年窗口内去重后的完整新闻列表，由唯一滚动视图承载，不再做
   * 分页截断或双页翻页器。
   */
  private static void addNewsFeedBlock(
      Column body, CompanyResearchContentV1.NewsFeedBlockV1 block) {
    for (CompanyResearchContentV1.NewsCardV1 card : block.cards()) {
      body.addChild(new CompanyNewsCardViewV1(card));
    }
  }

  private static TextRole role(CompanyResearchContentV1.TextRoleV1 role) {
    switch (role) {
      case SECTION:
        return new TextRole(
            UiTextStyle.singleLine("insignia15LTaa", 18).wrap(true, 2).ellipsize(false));
      case CAPTION:
        return new TextRole(
            UiTextStyle.singleLine("insignia15LTaa", 18).wrap(true, 8).ellipsize(false).lineGap(1));
      case BODY:
      default:
        return new TextRole(
            UiTextStyle.singleLine("default", 15).wrap(true, 64).ellipsize(false).lineGap(2));
    }
  }

  private static final class TextRole {
    private final UiTextStyle textStyle;

    private TextRole(UiTextStyle textStyle) {
      this.textStyle = textStyle;
    }
  }
}
