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
    Column body = new Column(UiStyle.of().fillWidth(true).padding(12).gap(10));
    for (CompanyResearchContentV1.BlockV1 block : checkedContent.blocks()) {
      if (block instanceof CompanyResearchContentV1.TextBlockV1) {
        addTextBlock(body, (CompanyResearchContentV1.TextBlockV1) block);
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
    scrollView = new ScrollView(UiStyle.of().fillWidth(true).padding(CONTENT_PADDING), body);
    addChild(tabs);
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

  /**
   * 返回由真实正文测量结果决定的底部剩余观察窗；正文填满滚动视口或剩余不足时为空矩形。
   *
   * <p>预览和运行时都读取这同一份局部几何，不各自写死坐标。
   */
  public UiRect portholeBounds() {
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
    result.add(scrollView);
    if (previousButton != null) {
      result.add(previousButton);
      result.add(nextButton);
    }
    return Collections.unmodifiableList(result);
  }

  /** 与运行时和预览共用的资讯可见行预算。 */
  public static int newsPageCapacity(int viewportHeight) {
    int available = Math.max(0, viewportHeight - TAB_HEIGHT - PAGER_HEIGHT - 64);
    // 卡片正文完整换行后高度远高于旧表格行；按真实卡片高度预算，避免单页堆满后滚轮尺度失衡。
    return Math.max(1, Math.min(3, available / 164));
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
      UiLayoutPass.layoutChild(scrollView, UiRect.EMPTY, context);
    } else {
      UiLayoutPass.layoutChild(
          scrollView,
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
   * 把新闻卡片组加入公司正文列。
   *
   * <p>每张卡片保持完整标题和正文；外层 ScrollView 负责纵向滚动，卡片不自行裁剪，也不把长文案 重新压缩成单行。卡片数量由调用方分页控制，因而不会在长期游玩后一次性构造无限节点。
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
