/*
 * 职责：把可滚动交易表单与底部固定仓位卡组合为同一 retained 票据视图。
 * 输入/输出：固定视口、表单规格和可选仓位卡输出 tabs-free 票据树；不读取业务值。
 * 不变量：顶部表单只有一个 ScrollView；仓位卡不覆盖滚动区；动作/滑杆 ID 在整张票据内唯一。
 * 边界：不构造订单、不计算保证金、不开启 Modal；动作只调用内容规格注入的回调。
 * 失败语义：非正尺寸或重复动作/滑杆 ID 在构造期拒绝；紧凑高度优先保留操作表单而非挤掉按钮。
 * 最近修改：2027-01-02。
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

/** 运行时与 Java2D 示意共同消费的完整交易票据 retained 视图。 */
public final class TradingTicketViewV1 extends UiContainer {
  /** 一张票据的顶部表单和底部仓位卡规格。 */
  public static final class Content {
    private final TradingFormContentV1 form;
    private final TradingFormContentV1 positionCard;
    private final int positionCardHeight;

    public Content(
        TradingFormContentV1 form, TradingFormContentV1 positionCard, int positionCardHeight) {
      this.form = Objects.requireNonNull(form, "form");
      this.positionCard = positionCard;
      if (positionCard == null && positionCardHeight != 0) {
        throw new IllegalArgumentException("card height requires a position card");
      }
      if (positionCard != null && positionCardHeight <= 0) {
        throw new IllegalArgumentException("position card height must be positive");
      }
      this.positionCardHeight = positionCardHeight;
    }

    public TradingFormContentV1 form() {
      return form;
    }

    public TradingFormContentV1 positionCard() {
      return positionCard;
    }

    public int positionCardHeight() {
      return positionCardHeight;
    }
  }

  private static final int CARD_HORIZONTAL_INSET = TradingWorkstationMetricsV1.SPACE_BETWEEN_GROUPS;
  private static final int CARD_GAP = TradingWorkstationMetricsV1.SPACE_IN_GROUP;
  private static final int MINIMUM_FORM_HEIGHT = 96;
  private static final int SCROLL_PADDING = 4;

  private final int width;
  private final int height;
  private final TradingFormViewV1 form;
  private final ScrollView scrollView;
  private final TradingPositionCardViewV1 positionCard;
  private final int requestedCardHeight;
  private final List<UiNode> focusTargets;

  public TradingTicketViewV1(int width, int height, Content content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("trading ticket requires positive width and height");
    }
    Content checked = Objects.requireNonNull(content, "content");
    this.width = width;
    this.height = height;
    UiProductionDataChainV1.bindField(this, "ticket.side");
    UiProductionDataChainV1.bindField(this, "ticket.mode");
    UiProductionDataChainV1.bindField(this, "ticket.financing");
    UiProductionDataChainV1.bindField(this, "ticket.leverage");
    UiProductionDataChainV1.bindField(this, "ticket.quantity");
    UiProductionDataChainV1.bindField(this, "ticket.price");
    UiProductionDataChainV1.bindField(this, "ticket.execution");
    UiProductionDataChainV1.bindField(this, "ticket.auto_batch");
    UiProductionDataChainV1.bindField(this, "ticket.preview");
    UiProductionDataChainV1.bindField(this, "ticket.submit.enabled");
    UiProductionDataChainV1.bindField(this, "position.close");
    UiProductionDataChainV1.bindField(this, "position.exit_plan");
    this.requestedCardHeight = checked.positionCardHeight;
    form =
        new TradingFormViewV1(
            checked.form,
            TradingWorkstationMetricsV1.SPACE_BETWEEN_GROUPS,
            TradingWorkstationMetricsV1.SPACE_IN_CONTROL);
    scrollView =
        new ScrollView(UiStyle.of().fillWidth(true).fillHeight(true).padding(SCROLL_PADDING), form);
    addChild(scrollView);
    positionCard =
        checked.positionCard == null
            ? null
            : new TradingPositionCardViewV1(
                Math.max(1, width - CARD_HORIZONTAL_INSET * 2),
                checked.positionCardHeight,
                checked.positionCard);
    if (positionCard != null) {
      addChild(positionCard);
      validateUniqueIdentifiers(form, positionCard);
    }
    List<UiNode> targets = new ArrayList<UiNode>();
    targets.add(scrollView);
    targets.addAll(form.focusTargets());
    if (positionCard != null) {
      targets.addAll(positionCard.focusTargets());
    }
    focusTargets = Collections.unmodifiableList(targets);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    // 宿主在存在舷窗时只画单色圆环，不能提供一级面板厚度；票据必须用与宿主完全相同的
    // 页面级切角和四段装甲补齐外框。早期误用卡片级 fillPanelWithPortholeOpening 会覆盖厚边，
    // 让实机右侧面板退成细线框；再次改动时不得把普通卡片原语用于整张一级票据。
    UiRoundedGlassPaintV1.fillArmorLayeredWithPortholeOpening(
        context,
        bounds(),
        context.theme().colors().surface(),
        1f,
        UiRoundedGlassPaintV1.panelRadius(context),
        portholeBounds());
    super.paint(context);
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The ticket owns the retained form and callers inspect its stable nodes.")
  public TradingFormViewV1 form() {
    return form;
  }

  public Button action(String id) {
    if (form.hasAction(id)) {
      return form.action(id);
    }
    if (positionCard != null && positionCard.form().hasAction(id)) {
      return positionCard.action(id);
    }
    throw new IllegalArgumentException("unknown trading ticket action: " + id);
  }

  public TradingTextFieldV1 textField(String id) {
    if (form.hasTextField(id)) {
      return form.textField(id);
    }
    if (positionCard != null && positionCard.hasTextField(id)) {
      return positionCard.textField(id);
    }
    throw new IllegalArgumentException("unknown trading ticket text field: " + id);
  }

  public boolean hasTextField(String id) {
    return form.hasTextField(id) || (positionCard != null && positionCard.hasTextField(id));
  }

  public TradingSliderV1 slider(String id) {
    if (form.hasSlider(id)) {
      return form.slider(id);
    }
    if (positionCard != null && positionCard.form().hasSlider(id)) {
      return positionCard.slider(id);
    }
    throw new IllegalArgumentException("unknown trading ticket slider: " + id);
  }

  public Text text(String id) {
    if (form.hasText(id)) {
      return form.text(id);
    }
    if (positionCard != null && positionCard.form().hasText(id)) {
      return positionCard.form().text(id);
    }
    throw new IllegalArgumentException("unknown trading ticket text: " + id);
  }

  public boolean hasText(String id) {
    return form.hasText(id) || (positionCard != null && positionCard.form().hasText(id));
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the scroll viewport and the root intentionally registers it.")
  public ScrollView scrollView() {
    return scrollView;
  }

  /**
   * 返回票据表单实测内容底部之后的剩余观察窗；内容填满表单滚动区时为空矩形。
   *
   * <p>预览与运行时读取同一份局部几何，仓位卡固定在底部不参与开口。票据表单只占自身滚动区，舷窗在该视口的共享安全边距内吃满剩余宽高；
   * 表单增长时自动收缩，空间不足时隐藏，不会压到固定在底部的仓位卡。
   */
  public UiRect portholeBounds() {
    UiRect viewport = scrollView.contentViewport();
    if (!viewport.isPositive()) {
      // 视口尚未布局或仓位卡挤压后表单区为零尺寸时 fail-closed，避免向宿主壳层提交非法开口。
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
    // 共享几何只根据表单滚动区计算开口；仓位卡位于独立子节点，其边界不会被这里覆盖或重新分配。
    return remaining == null
        ? UiRect.EMPTY
        : UiRect.of(remaining.x(), remaining.y(), remaining.width(), remaining.height());
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The card is a retained child owned by this ticket view.")
  public TradingPositionCardViewV1 positionCard() {
    return positionCard;
  }

  public List<UiNode> focusTargets() {
    return focusTargets;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, width, height);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int viewWidth = Math.max(1, Math.round(assignedBounds.width()));
    int viewHeight = Math.max(1, Math.round(assignedBounds.height()));
    int originX = Math.round(assignedBounds.x());
    int originY = Math.round(assignedBounds.y());
    if (positionCard == null) {
      UiLayoutPass.layoutChild(
          scrollView, UiRect.of(originX, originY, viewWidth, viewHeight), context);
      return;
    }
    int cardHeight =
        Math.min(requestedCardHeight, Math.max(0, viewHeight - CARD_GAP - MINIMUM_FORM_HEIGHT));
    int formHeight = Math.max(0, viewHeight - cardHeight - (cardHeight > 0 ? CARD_GAP : 0));
    if (formHeight <= 0) {
      UiLayoutPass.layoutChild(scrollView, UiRect.EMPTY, context);
    } else {
      UiLayoutPass.layoutChild(
          scrollView, UiRect.of(originX, originY, viewWidth, formHeight), context);
    }
    if (cardHeight <= 0) {
      UiLayoutPass.layoutChild(positionCard, UiRect.EMPTY, context);
    } else {
      UiLayoutPass.layoutChild(
          positionCard,
          UiRect.of(
              originX + CARD_HORIZONTAL_INSET,
              originY + viewHeight - cardHeight,
              Math.max(1, viewWidth - CARD_HORIZONTAL_INSET * 2),
              cardHeight),
          context);
    }
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  private static void validateUniqueIdentifiers(
      TradingFormViewV1 left, TradingPositionCardViewV1 right) {
    TradingFormViewV1 rightForm = right.form();
    for (String id : rightForm.actionIds()) {
      if (left.actionIds().contains(id)) {
        throw new IllegalArgumentException("duplicate trading ticket action id: " + id);
      }
    }
    for (String id : rightForm.sliderIds()) {
      if (left.sliderIds().contains(id)) {
        throw new IllegalArgumentException("duplicate trading ticket slider id: " + id);
      }
    }
    for (String id : rightForm.textFieldIds()) {
      if (left.textFieldIds().contains(id)
          || left.actionIds().contains(id)
          || left.sliderIds().contains(id)
          || left.textIds().contains(id)) {
        throw new IllegalArgumentException("duplicate trading ticket text field id: " + id);
      }
    }
    for (String id : left.textFieldIds()) {
      if (rightForm.actionIds().contains(id)
          || rightForm.sliderIds().contains(id)
          || rightForm.textIds().contains(id)) {
        throw new IllegalArgumentException("duplicate trading ticket text field id: " + id);
      }
    }
    for (String id : rightForm.textIds()) {
      if (left.textIds().contains(id)) {
        throw new IllegalArgumentException("duplicate trading ticket text id: " + id);
      }
    }
  }
}
