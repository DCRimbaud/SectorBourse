/*
 * 职责：把 ContextHeaderContentV1 绘制为单一圆角信息条和两行安全文本区的 retained 组件。
 * 输入/输出：固定宽高与已格式化内容输出单一 UiRoot 子树、可选动作按钮和稳定文本边界。
 * 不变量：标题/主值与底部说明不重叠；长文案只在各自安全区省略；动作按钮不移动命中边界或压住文字。
 * 边界：不读取运行时、不格式化业务值、不发明第二套焦点或滚动；动作只调用内容回调。
 * 失败语义：非正尺寸、空内容或非法文本顺序在构造期拒绝；动作契约变化时拒绝原地更新。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 工作台所有一级页面共享的顶部上下文信息条。 */
public final class ContextHeaderViewV1 extends UiContainer {
  private static final int SIDE_PADDING = 12;
  private static final int ACTION_HEIGHT = 24;
  private static final int LEADING_LEFT = 14;
  private static final int TRAILING_GAP = 8;
  private static final int DETAIL_GAP = 12;
  private static final float ROW_ONE_TOP = 4f;
  private static final float ROW_TWO_TOP = 29f;
  private static final float ROW_ONE_HEIGHT = 22f;
  private static final float ROW_TWO_HEIGHT = 18f;
  private static final String TITLE_FONT = "insignia15LTaa";
  private static final String BODY_FONT = "default";

  private final int width;
  private final int height;
  private final Button actionButton;
  private ContextHeaderContentV1 content;
  private List<UiRect> textBounds = Collections.emptyList();

  /** 使用已验证内容构建固定尺寸信息条。 */
  public ContextHeaderViewV1(int width, int height, ContextHeaderContentV1 content) {
    super(UiStyle.fixed(width, height));
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("context header requires positive width and height");
    }
    this.width = width;
    this.height = height;
    this.content = Objects.requireNonNull(content, "content");
    UiProductionDataChainV1.bindField(this, "workspace.context.header");
    ContextHeaderContentV1.ActionV1 action = content.action();
    actionButton =
        action == null
            ? null
            : new Button(
                UiStyle.of().height(ACTION_HEIGHT).padding(3),
                action.label(),
                UiTextStyle.singleLine(TITLE_FONT, 14)
                    .alignment(UiTextAlignment.CENTER)
                    .ellipsize(false),
                action.tone().argb(),
                action.tone().argb(),
                ignored -> {
                  action.activation().run();
                  return true;
                });
    if (actionButton != null) {
      UiProductionDataChainV1.bindControl(actionButton, action.id());
      if ("context-watchlist-toggle".equals(action.id())) {
        UiProductionDataChainV1.bindField(this, "watchlist.preferences");
        UiProductionDataChainV1.bindField(this, "market.watchlist.rows");
      } else if ("sxb.company.migration.review".equals(action.id())) {
        UiProductionDataChainV1.bindField(this, "company_migration.state");
      }
      actionButton.setEnabled(action.enabled());
      actionButton.setSelected(action.selected());
      addChild(actionButton);
    }
  }

  /** 返回可选动作按钮；没有动作时为空。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the retained action button and tests inspect its state.")
  public Button actionButton() {
    return actionButton;
  }

  /** 返回当前聚焦目标；无动作时为空列表。 */
  public List<UiNode> focusTargets() {
    if (actionButton == null) {
      return Collections.emptyList();
    }
    return Collections.<UiNode>singletonList(actionButton);
  }

  /** 返回最近一次绘制提交的文本边界，用于验证两行安全区和相邻列不重叠。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The view owns the immutable paint bounds snapshot for tests and hosts.")
  public List<UiRect> textBounds() {
    return textBounds;
  }

  /**
   * 原地更新已格式化的标题、数值和状态；动作 ID 或色调变化时拒绝并要求宿主重建视图。
   *
   * @return 是否成功原地更新
   */
  public boolean updateContent(ContextHeaderContentV1 next) {
    ContextHeaderContentV1 checked = Objects.requireNonNull(next, "next");
    if (!sameActionContract(content.action(), checked.action())) {
      return false;
    }
    content = checked;
    if (actionButton != null) {
      ContextHeaderContentV1.ActionV1 action = checked.action();
      actionButton.setLabel(action.label());
      actionButton.setEnabled(action.enabled());
      actionButton.setSelected(action.selected());
    }
    invalidateLayout();
    return true;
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
    if (actionButton == null) {
      return;
    }
    int viewWidth = Math.max(1, Math.round(assignedBounds.width()));
    MeasureResult measured =
        actionButton.measure(
            MeasureSpec.unspecified(), MeasureSpec.exactly(ACTION_HEIGHT), context);
    int maximum =
        Math.max(
            1,
            Math.min(
                Math.max(1, viewWidth - SIDE_PADDING * 2 - 80), Math.round(viewWidth * 0.42f)));
    int actionWidth = Math.min(maximum, Math.max(48, Math.max(ACTION_HEIGHT, measured.width())));
    UiLayoutPass.layoutChild(
        actionButton,
        UiRect.of(
            Math.max(SIDE_PADDING, Math.round(assignedBounds.right()) - SIDE_PADDING - actionWidth),
            Math.round(assignedBounds.y()) + 4,
            Math.max(1, actionWidth),
            ACTION_HEIGHT),
        context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    List<UiRect> painted = new ArrayList<UiRect>();
    context.pushClip(bounds());
    try {
      UiRect area = bounds();
      float left = area.x() + LEADING_LEFT;
      float right =
          actionButton != null && actionButton.bounds().isPositive()
              ? actionButton.bounds().x() - 10f
              : area.right() - SIDE_PADDING;
      right = Math.max(left + 1f, right);
      float rowOneTop = area.y() + ROW_ONE_TOP;
      paintTrailingAndLeading(context, painted, left, right, rowOneTop, content);
      paintDetailRow(context, painted, left, area.right() - SIDE_PADDING, area.y() + ROW_TWO_TOP);
      textBounds = Collections.unmodifiableList(painted);
      super.paint(context);
    } finally {
      context.popClip();
    }
  }

  private void paintTrailingAndLeading(
      UiRenderContext context,
      List<UiRect> painted,
      float left,
      float right,
      float top,
      ContextHeaderContentV1 current) {
    float available = Math.max(1f, right - left);
    float rawValue = context.textWidth(current.trailingValue(), TITLE_FONT);
    float rawMeta = context.textWidth(current.trailingMeta(), BODY_FONT);
    boolean hasValue = !current.trailingValue().isEmpty();
    boolean hasMeta = !current.trailingMeta().isEmpty();
    float gap = hasValue && hasMeta ? TRAILING_GAP : 0f;
    float maximumTrailing = Math.max(0f, available * 0.56f);
    float trailingWidth;
    if (!hasValue && !hasMeta) {
      trailingWidth = 0f;
    } else if (rawValue + rawMeta + gap <= maximumTrailing) {
      trailingWidth = rawValue + rawMeta + gap;
    } else {
      trailingWidth = maximumTrailing;
    }
    float leadingWidth = Math.max(1f, available - trailingWidth - (trailingWidth > 0f ? 10f : 0f));
    if (!current.leading().isEmpty()) {
      drawFitted(
          context,
          painted,
          current.leading(),
          UiRect.of(left, top, leadingWidth, ROW_ONE_HEIGHT),
          TITLE_FONT,
          current.leadingTone().argb(),
          UiTextAlignment.LEFT,
          current.leadingHighlights());
    }
    if (trailingWidth <= 0f) {
      return;
    }
    float startX = right - trailingWidth;
    if (hasValue && hasMeta) {
      float valueWidth =
          Math.min(
              rawValue,
              Math.max(1f, trailingWidth - gap - Math.min(rawMeta, trailingWidth * 0.5f)));
      valueWidth = Math.max(1f, Math.min(valueWidth, trailingWidth - gap - 1f));
      float metaWidth = Math.max(1f, trailingWidth - gap - valueWidth);
      drawFitted(
          context,
          painted,
          current.trailingValue(),
          UiRect.of(startX, top, valueWidth, ROW_ONE_HEIGHT),
          TITLE_FONT,
          current.trailingTone().argb(),
          UiTextAlignment.RIGHT);
      drawFitted(
          context,
          painted,
          current.trailingMeta(),
          UiRect.of(startX + valueWidth + gap, top, metaWidth, ROW_ONE_HEIGHT),
          BODY_FONT,
          current.trailingTone().argb(),
          UiTextAlignment.RIGHT);
    } else {
      drawFitted(
          context,
          painted,
          hasValue ? current.trailingValue() : current.trailingMeta(),
          UiRect.of(startX, top, trailingWidth, ROW_ONE_HEIGHT),
          hasValue ? TITLE_FONT : BODY_FONT,
          current.trailingTone().argb(),
          UiTextAlignment.RIGHT);
    }
  }

  private void paintDetailRow(
      UiRenderContext context, List<UiRect> painted, float left, float right, float top) {
    float available = Math.max(1f, right - left);
    float rawRight = context.textWidth(content.detailRight(), BODY_FONT);
    boolean hasDetail = !content.detail().isEmpty();
    boolean hasRight = !content.detailRight().isEmpty();
    float rightWidth = 0f;
    if (hasRight) {
      rightWidth = hasDetail ? Math.min(rawRight, Math.max(1f, available * 0.42f)) : available;
      if (hasDetail) {
        rightWidth = Math.min(rightWidth, Math.max(1f, available - 48f));
      }
    }
    float detailWidth =
        hasDetail ? Math.max(1f, available - rightWidth - (hasRight ? DETAIL_GAP : 0f)) : 0f;
    if (hasDetail) {
      drawFitted(
          context,
          painted,
          content.detail(),
          UiRect.of(left, top, detailWidth, ROW_TWO_HEIGHT),
          BODY_FONT,
          content.detailTone().argb(),
          UiTextAlignment.LEFT);
    }
    if (hasRight) {
      drawFitted(
          context,
          painted,
          content.detailRight(),
          UiRect.of(right - rightWidth, top, rightWidth, ROW_TWO_HEIGHT),
          BODY_FONT,
          content.detailRightTone().argb(),
          UiTextAlignment.RIGHT,
          content.detailRightHighlights());
    }
  }

  private static void drawFitted(
      UiRenderContext context,
      List<UiRect> painted,
      String text,
      UiRect bounds,
      String font,
      int argb,
      UiTextAlignment alignment) {
    drawFitted(
        context,
        painted,
        text,
        bounds,
        font,
        argb,
        alignment,
        Collections.<UiTextHighlightV1>emptyList());
  }

  private static void drawFitted(
      UiRenderContext context,
      List<UiRect> painted,
      String text,
      UiRect bounds,
      String font,
      int argb,
      UiTextAlignment alignment,
      List<UiTextHighlightV1> highlights) {
    if (text == null || text.isEmpty() || bounds.width() <= 0f) {
      return;
    }
    String fitted = fitLine(context, text, font, bounds.width());
    if (fitted.isEmpty()) {
      return;
    }
    context.pushClip(bounds);
    try {
      UiHighlightedTextV1.draw(context, fitted, bounds, font, argb, 1f, alignment, highlights);
      painted.add(bounds);
    } finally {
      context.popClip();
    }
  }

  private static String fitLine(
      UiRenderContext context, String text, String font, float maximumWidth) {
    if (maximumWidth <= 0f || text.isEmpty()) {
      return "";
    }
    if (context.textWidth(text, font) <= maximumWidth) {
      return text;
    }
    String ellipsis = "...";
    if (context.textWidth(ellipsis, font) >= maximumWidth) {
      return "";
    }
    int end = text.length();
    while (end > 0) {
      end = text.offsetByCodePoints(end, -1);
      String candidate = text.substring(0, end) + ellipsis;
      if (context.textWidth(candidate, font) <= maximumWidth) {
        return candidate;
      }
    }
    return ellipsis;
  }

  private static boolean sameActionContract(
      ContextHeaderContentV1.ActionV1 current, ContextHeaderContentV1.ActionV1 next) {
    if (current == null || next == null) {
      return current == next;
    }
    return current.id().equals(next.id()) && current.tone() == next.tone();
  }
}
