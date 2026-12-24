/*
 * 职责：把交易表单放进固定视口的唯一 ScrollView，供订单侧栏和账户钱包票据共同使用。
 * 输入/输出：固定宽高与表单内容输出 retained 面板；滚动、按钮与滑杆共享同一棵子树。
 * 不变量：只有一个滚动 owner；视口外不命中；焦点先进入滚动区再到内部动作和滑杆。
 * 边界：不读取业务状态、不重复表单布局、不拥有 Modal 或业务写入。
 * 失败语义：非正尺寸在构造期拒绝；空动作 ID 由 TradingFormViewV1 拒绝。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;

/** 带单一滚动视口的共享交易面板。 */
public final class TradingPanelViewV1 extends UiContainer {
  private final int width;
  private final int height;
  private final TradingFormViewV1 form;
  private final ScrollView scrollView;
  private final List<UiNode> focusTargets;
  private final boolean paintFrameAccents;
  private static final int SCROLL_PADDING = 4;

  public TradingPanelViewV1(
      int width, int height, TradingFormContentV1 content, int padding, int gap) {
    this(width, height, content, padding, gap, true);
  }

  TradingPanelViewV1(
      int width,
      int height,
      TradingFormContentV1 content,
      int padding,
      int gap,
      boolean paintFrameAccents) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("trading panel requires positive width and height");
    }
    this.width = width;
    this.height = height;
    this.paintFrameAccents = paintFrameAccents;
    bindSurfaceFields(content);
    form =
        new TradingFormViewV1(
            content,
            TradingWorkstationMetricsV1.snap(padding),
            TradingWorkstationMetricsV1.snap(gap));
    scrollView =
        new ScrollView(UiStyle.of().fillWidth(true).fillHeight(true).padding(SCROLL_PADDING), form);
    addChild(scrollView);
    List<UiNode> targets = new ArrayList<UiNode>();
    targets.add(scrollView);
    targets.addAll(form.focusTargets());
    focusTargets = Collections.unmodifiableList(targets);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (paintFrameAccents && bounds().isPositive()) {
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
      justification = "The panel owns the retained form and callers register or inspect its nodes.")
  public TradingFormViewV1 form() {
    return form;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the scroll viewport and the root intentionally registers it.")
  public ScrollView scrollView() {
    return scrollView;
  }

  /**
   * 返回表单实测内容底部之后的剩余观察窗；内容填满或剩余不足时为空矩形。
   *
   * <p>预览与运行时读取同一份局部几何，侧栏内容增多时窗口自动收缩并隐藏。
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
            SCROLL_PADDING);
    return remaining == null
        ? UiRect.EMPTY
        : UiRect.of(remaining.x(), remaining.y(), remaining.width(), remaining.height());
  }

  public Button action(String id) {
    return form.action(id);
  }

  public TradingTextFieldV1 textField(String id) {
    return form.textField(id);
  }

  public boolean hasTextField(String id) {
    return form.hasTextField(id);
  }

  public TradingSliderV1 slider(String id) {
    return form.slider(id);
  }

  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  private void bindSurfaceFields(TradingFormContentV1 content) {
    if ("company".equals(content.dataChainSurface())) {
      UiProductionDataChainV1.bindField(this, "company.research.content");
      UiProductionDataChainV1.bindField(this, "company_migration.state");
      UiProductionDataChainV1.bindField(this, "company_migration.action");
      UiProductionDataChainV1.bindField(this, "diagnostics.runtime");
      UiProductionDataChainV1.bindField(this, "dividends.announcements");
      UiProductionDataChainV1.bindField(this, "dividends.claims");
      UiProductionDataChainV1.bindField(this, "dividends.payments");
      UiProductionDataChainV1.bindField(this, "dividends.pending");
      return;
    }
    boolean exitPlan = containsAction(content, "exit-plan-apply");
    boolean orders = containsAction(content, "cancel-selected-order");
    if (exitPlan) {
      UiProductionDataChainV1.bindField(this, "exit_plan.modal");
      UiProductionDataChainV1.bindField(this, "exit_plan.mode");
      UiProductionDataChainV1.bindField(this, "exit_plan.basis");
      UiProductionDataChainV1.bindField(this, "exit_plan.price");
      UiProductionDataChainV1.bindField(this, "exit_plan.percent");
      UiProductionDataChainV1.bindField(this, "exit_plan.distance");
      UiProductionDataChainV1.bindField(this, "exit_plan.ratio");
      UiProductionDataChainV1.bindField(this, "exit_plan.tif");
      UiProductionDataChainV1.bindField(this, "exit_plan.summary");
      UiProductionDataChainV1.bindField(this, "exit_plan.apply");
    } else if (orders) {
      UiProductionDataChainV1.bindField(this, "orders.selected");
      UiProductionDataChainV1.bindField(this, "orders.rows");
    } else if (containsAction(content, "wallet-deposit-submit")) {
      UiProductionDataChainV1.bindField(this, "account.wallet");
    } else {
      UiProductionDataChainV1.bindField(this, "diagnostics.runtime");
      UiProductionDataChainV1.bindField(this, "company_migration.state");
      UiProductionDataChainV1.bindField(this, "company_migration.action");
    }
  }

  private static boolean containsAction(TradingFormContentV1 content, String id) {
    for (TradingFormContentV1.BlockV1 block : content.blocks()) {
      if (containsAction(block, id)) {
        return true;
      }
    }
    return false;
  }

  private static boolean containsAction(TradingFormContentV1.BlockV1 block, String id) {
    if (block instanceof TradingFormContentV1.GroupBlockV1) {
      for (TradingFormContentV1.BlockV1 child :
          ((TradingFormContentV1.GroupBlockV1) block).blocks()) {
        if (containsAction(child, id)) {
          return true;
        }
      }
      return false;
    }
    if (!(block instanceof TradingFormContentV1.RowBlockV1)) {
      return false;
    }
    for (TradingFormContentV1.CellV1 cell : ((TradingFormContentV1.RowBlockV1) block).cells()) {
      if (cell.kind() == TradingFormContentV1.CellKindV1.BUTTON
          && cell.action() != null
          && id.equals(cell.action().id())) {
        return true;
      }
    }
    return false;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, height);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiLayoutPass.layoutChild(
        scrollView,
        UiRect.of(
            Math.round(assignedBounds.x()),
            Math.round(assignedBounds.y()),
            Math.max(1, Math.round(assignedBounds.width())),
            Math.max(1, Math.round(assignedBounds.height()))),
        context);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }
}
