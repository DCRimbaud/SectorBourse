/*
 * 职责：提供非模态可拖动浮窗的共享装甲底板、标题栏、关闭按钮、边界拖动和主题着色。
 * 数据流：子类提供标题、关闭文案、首选尺寸和正文布局；控制器只把期望坐标回传父视图夹紧。
 * 边界：浮窗仅拦截自身矩形输入，不创建遮罩、不阻断背景点击、不持有业务状态或交易动作。
 * 失败语义：空标题、空关闭文案、非法拖动坐标在构造或更新时拒绝，避免出现无法关闭或越界窗口。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;

/** 所有可拖动非模态信息浮窗共用的 retained 框架。 */
abstract class FloatingWindowV1 extends UiContainer {
  static final int PADDING = 12;
  static final int HEADER_HEIGHT = 42;
  static final int HEADER_GAP = 4;
  static final int CLOSE_WIDTH = 66;
  static final int CLOSE_HEIGHT = 28;
  private static final Runnable NO_CLOSE_ACTION = () -> {};

  /** 父视图接收拖动中的期望绝对坐标，并负责按自身内容区夹紧。 */
  @FunctionalInterface
  interface MoveHandlerV1 {
    void moveRequested(float desiredX, float desiredY);
  }

  private final Text title;
  private final Button closeButton;
  private Runnable closeAction = NO_CLOSE_ACTION;
  private MoveHandlerV1 moveHandler;
  private boolean dragging;
  private float dragOffsetX;
  private float dragOffsetY;

  @SuppressFBWarnings(
      value = "CT_CONSTRUCTOR_THROW",
      justification = "抽象浮窗只在构造阶段校验标题和关闭文案；失败实例不会逃逸，且类不提供 finalizer。")
  protected FloatingWindowV1(
      String titleText, String closeLabel, String closeControlId, MoveHandlerV1 moveHandler) {
    super(UiStyle.of().fillWidth(true));
    String checkedTitle = requireText(titleText, "floating window title");
    String checkedCloseLabel = requireText(closeLabel, "floating window close label");
    this.moveHandler = Objects.requireNonNull(moveHandler, "moveHandler");
    UiTheme.Colors colors = UiTheme.defaults().colors();
    title =
        new Text(
            UiStyle.of().fillWidth(true),
            checkedTitle,
            UiTextStyle.singleLine("insignia15LTaa", 16).wrap(true, 2).ellipsize(false).lineGap(1),
            colors.text(),
            1f);
    // 关闭按钮只转发现有会话动作；基类构造阶段不能虚调用尚未初始化的子类字段。
    closeButton =
        new Button(
            UiStyle.of(),
            checkedCloseLabel,
            UiTextStyle.singleLine("default12", 13)
                .alignment(UiTextAlignment.CENTER)
                .wrap(true, 1)
                .ellipsize(false),
            colors.mutedText(),
            ignored -> {
              closeAction.run();
              return true;
            });
    UiProductionDataChainV1.bindControl(closeButton, closeControlId);
    addChild(title);
    addChild(closeButton);
  }

  /** 在子类完成字段初始化后绑定当前会话的关闭动作；空动作直接拒绝，避免出现无法关闭的浮窗。 */
  protected final void setCloseAction(Runnable action) {
    closeAction = Objects.requireNonNull(action, "closeAction");
  }

  /** 返回包括内边距、标题栏和正文在内的完整首选高度。 */
  protected abstract int preferredHeight();

  /** 返回父视图分配宽度时使用的首选宽度。 */
  protected abstract int preferredWidth();

  /** 标题栏下方正文区的布局钩子。 */
  protected abstract void layoutBody(
      UiRect assignedBounds, UiTextMeasureContext context, int bodyTop);

  protected final Button closeButton() {
    return closeButton;
  }

  protected final void configureHeader(
      String nextTitle, int titleColorArgb, String nextCloseLabel) {
    title.setText(requireText(nextTitle, "floating window title"));
    title.setColorArgb(titleColorArgb);
    closeButton.setLabel(requireText(nextCloseLabel, "floating window close label"));
  }

  protected final void setMoveHandler(MoveHandlerV1 next) {
    moveHandler = Objects.requireNonNull(next, "moveHandler");
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, preferredWidth(), preferredHeight());
  }

  @Override
  protected final void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected final void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int x = Math.round(assignedBounds.x()) + PADDING;
    int y = Math.round(assignedBounds.y()) + PADDING;
    int width = Math.max(1, Math.round(assignedBounds.width()) - PADDING * 2);
    UiLayoutPass.layoutChild(
        closeButton, UiRect.of(x + width - CLOSE_WIDTH, y, CLOSE_WIDTH, CLOSE_HEIGHT), context);
    int titleWidth = Math.max(1, width - CLOSE_WIDTH - 8);
    UiLayoutPass.layoutChild(title, UiRect.of(x, y, titleWidth, HEADER_HEIGHT), context);
    layoutBody(assignedBounds, context, y + HEADER_HEIGHT + HEADER_GAP);
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN
        && !dragging
        && event.y() <= bounds().y() + PADDING + HEADER_HEIGHT) {
      dragging = true;
      dragOffsetX = event.x() - bounds().x();
      dragOffsetY = event.y() - bounds().y();
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE && dragging) {
      if (!event.primaryButtonDown()) {
        dragging = false;
        return true;
      }
      moveHandler.moveRequested(event.x() - dragOffsetX, event.y() - dragOffsetY);
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP && dragging) {
      dragging = false;
      return true;
    }
    return false;
  }

  @Override
  protected void onPointerCaptureCancelled() {
    dragging = false;
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiRoundedGlassPaintV1.fillArmorLayered(
        context, bounds(), context.theme().colors().surfaceAlternate(), 1f, 12f);
    super.paint(context);
  }

  private static String requireText(String value, String field) {
    String checked = Objects.requireNonNull(value, field).trim();
    if (checked.isEmpty() || checked.length() > 160) {
      throw new IllegalArgumentException(field + " must contain 1 to 160 characters");
    }
    return checked;
  }
}
