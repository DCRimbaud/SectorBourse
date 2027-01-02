/*
 * 职责：在 retained tree 中测量并绘制一段可换行、可省略的本地化文本，并可只高亮精确子串。
 * 输入/输出：文本内容、文本规格和父级约束输出行列表、自然尺寸和绘制命令。
 * 不变量：绘制行与测量行完全相同；高亮换色间距先计入排版预算；文本不会越过节点内容区；代理对不会被切断。
 * 边界：不执行本地化、不创建 LabelAPI、不读取业务状态或交易命令。
 * 最近修改：2027-01-02。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 由共享布局引擎先测量、再绘制的文本叶子。 */
public final class Text extends UiNode {
  private String text;
  private UiTextStyle textStyle;
  private int colorArgb;
  private float opacity;
  private final List<UiTextHighlightV1> highlights;
  private UiTextLayoutV1 textLayout = UiTextLayoutV1.empty();
  private int highlightGapBudget;

  /** 使用显式布局样式和文本规格创建文本节点。 */
  public Text(UiStyle style, String text, UiTextStyle textStyle, int colorArgb, float opacity) {
    this(style, text, textStyle, colorArgb, opacity, Collections.<UiTextHighlightV1>emptyList());
  }

  /** 创建可对单个精确子串使用独立颜色的文本节点。 */
  public Text(
      UiStyle style,
      String text,
      UiTextStyle textStyle,
      int colorArgb,
      float opacity,
      String highlightText,
      int highlightColorArgb) {
    this(
        style,
        text,
        textStyle,
        colorArgb,
        opacity,
        highlightText == null || highlightText.isEmpty() || (highlightColorArgb >>> 24) == 0
            ? Collections.<UiTextHighlightV1>emptyList()
            : Collections.singletonList(new UiTextHighlightV1(highlightText, highlightColorArgb)));
  }

  /** 创建可对多个精确子串分别着色的文本节点。 */
  public Text(
      UiStyle style,
      String text,
      UiTextStyle textStyle,
      int colorArgb,
      float opacity,
      List<UiTextHighlightV1> highlights) {
    super(style);
    this.text = Objects.requireNonNull(text, "text");
    this.textStyle = Objects.requireNonNull(textStyle, "textStyle");
    this.colorArgb = colorArgb;
    this.opacity = requireOpacity(opacity);
    List<UiTextHighlightV1> copied = new ArrayList<UiTextHighlightV1>();
    if (highlights != null) {
      for (UiTextHighlightV1 highlight : highlights) {
        copied.add(Objects.requireNonNull(highlight, "highlight"));
      }
    }
    this.highlights = Collections.unmodifiableList(copied);
  }

  public String text() {
    return text;
  }

  /** 替换文本；内容变化需要重新测量。 */
  public void setText(String value) {
    String next = Objects.requireNonNull(value, "value");
    if (text.equals(next)) {
      return;
    }
    text = next;
    textLayout = UiTextLayoutV1.empty();
    highlightGapBudget = 0;
    invalidateLayout();
  }

  public UiTextStyle textStyle() {
    return textStyle;
  }

  /** 替换文本规格；所有属性都可能影响换行和尺寸。 */
  public void setTextStyle(UiTextStyle value) {
    UiTextStyle next = Objects.requireNonNull(value, "value");
    if (textStyle.equals(next)) {
      return;
    }
    textStyle = next;
    textLayout = UiTextLayoutV1.empty();
    highlightGapBudget = 0;
    invalidateLayout();
  }

  public int colorArgb() {
    return colorArgb;
  }

  public void setColorArgb(int value) {
    if (colorArgb == value) {
      return;
    }
    colorArgb = value;
    invalidate(bounds());
  }

  public void setOpacity(float value) {
    float next = requireOpacity(value);
    if (Float.compare(opacity, next) == 0) {
      return;
    }
    opacity = next;
    invalidate(bounds());
  }

  public UiTextLayoutV1 textLayout() {
    return textLayout;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    int padding = style().padding();
    int widthLimit = UiBoxes.contentLimit(widthSpec, padding);
    highlightGapBudget = UiHighlightedTextV1.horizontalGapBudget(context, text, highlights);
    int gapBudget = highlightGapBudget;
    // 固定宽或父级限宽时，色段间隔必须从同一排版宽度中扣除；否则最后一字会在绘制阶段越过内容区。
    int layoutWidthLimit =
        widthLimit == Integer.MAX_VALUE ? widthLimit : Math.max(1, widthLimit - gapBudget);
    textLayout = UiTextLayoutEngineV1.layout(text, textStyle, layoutWidthLimit, context);
    int desiredWidth =
        UiBoxes.safeAdd(
            UiBoxes.safeAdd((int) Math.ceil(textLayout.width()), gapBudget),
            UiBoxes.safeAdd(padding, padding));
    int desiredHeight = UiBoxes.safeAdd(textLayout.height(), UiBoxes.safeAdd(padding, padding));
    return UiSizing.resolve(style(), widthSpec, heightSpec, desiredWidth, desiredHeight);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiBoxes.Box content = UiBoxes.contentBox(assignedBounds, style().padding());
    highlightGapBudget = UiHighlightedTextV1.horizontalGapBudget(context, text, highlights);
    textLayout =
        UiTextLayoutEngineV1.layout(
            text, textStyle, Math.max(1, content.width() - highlightGapBudget), context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    UiBoxes.Box content = UiBoxes.contentBox(bounds(), style().padding());
    if (!content.isPositive()) {
      return;
    }
    int layoutWidth = Math.max(1, content.width() - highlightGapBudget);
    if (Math.round(textLayout.width()) > layoutWidth) {
      highlightGapBudget = UiHighlightedTextV1.horizontalGapBudget(context, text, highlights);
      layoutWidth = Math.max(1, content.width() - highlightGapBudget);
      textLayout = UiTextLayoutEngineV1.layout(text, textStyle, layoutWidth, context);
    }
    context.pushClip(UiRect.of(content.x(), content.y(), content.width(), content.height()));
    try {
      float y = content.y() + Math.max(0f, (content.height() - textLayout.height()) * 0.5f);
      for (String line : textLayout.lines()) {
        UiHighlightedTextV1.draw(
            context,
            line,
            UiRect.of(content.x(), y, content.width(), textLayout.lineHeight()),
            textStyle.fontKey(),
            colorArgb,
            opacity,
            textStyle.alignment(),
            highlights);
        y += textLayout.lineStep();
      }
    } finally {
      context.popClip();
    }
  }

  private static float requireOpacity(float value) {
    if (!Float.isFinite(value) || value < 0f || value > 1f) {
      throw new IllegalArgumentException("opacity must be finite and in [0, 1]");
    }
    return value;
  }
}
