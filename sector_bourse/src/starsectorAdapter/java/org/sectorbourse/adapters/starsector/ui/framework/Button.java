/*
 * 职责：提供共享文本按钮的测量、层级填充、hover、选中状态和真实指针激活。
 * 输入/输出：标签和 Action 输出保留节点；按压/释放闭合为一次显式激活。
 * 不变量：禁用按钮不激活；释放点必须仍在按钮内；激活只发生一次。
 * 边界：按钮不执行交易校验，不读取业务状态，不创建透明 ButtonAPI 叠层。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 可进入任意 retained 容器的文本按钮。 */
public final class Button extends UiNode {
  private static final long CLICK_PULSE_NANOS = 240_000_000L;

  /** 一次按钮激活；返回是否已消费此次激活。 */
  @FunctionalInterface
  public interface Activation {
    boolean activate(Button button);
  }

  private String label;
  private final UiTextStyle textStyle;
  private final int textArgb;
  private final int selectedTextArgb;
  private final Activation activation;
  private final boolean drawChrome;
  private boolean enabled;
  private boolean selected;
  private boolean pressed;
  private boolean hovered;
  private boolean grouped;
  private boolean selectionFillSuppressed;
  private boolean calendarCell;
  private long clickPulseStartNanos = Long.MIN_VALUE;
  private UiTextLayoutV1 textLayout = UiTextLayoutV1.empty();

  /** 创建默认启用的按钮。 */
  public Button(
      UiStyle style, String label, UiTextStyle textStyle, int textArgb, Activation activation) {
    this(style, label, textStyle, textArgb, UiTheme.defaults().colors().focus(), activation, true);
  }

  /** 创建是否绘制内部矩形底板的按钮；外壳已提供边框时传 false。 */
  public Button(
      UiStyle style,
      String label,
      UiTextStyle textStyle,
      int textArgb,
      Activation activation,
      boolean drawChrome) {
    this(
        style,
        label,
        textStyle,
        textArgb,
        UiTheme.defaults().colors().focus(),
        activation,
        drawChrome);
  }

  /** 创建可单独指定选中态文字与焦点色的按钮；用于买卖等语义化动作。 */
  public Button(
      UiStyle style,
      String label,
      UiTextStyle textStyle,
      int textArgb,
      int selectedTextArgb,
      Activation activation) {
    this(style, label, textStyle, textArgb, selectedTextArgb, activation, true);
  }

  /** 创建由宿主绘制底板、并允许单独指定选中文字色与 chrome 策略的按钮。 */
  public Button(
      UiStyle style,
      String label,
      UiTextStyle textStyle,
      int textArgb,
      int selectedTextArgb,
      Activation activation,
      boolean drawChrome) {
    super(style);
    this.label = Objects.requireNonNull(label, "label");
    this.textStyle =
        Objects.requireNonNull(textStyle, "textStyle").alignment(UiTextAlignment.CENTER);
    this.textArgb = textArgb;
    this.selectedTextArgb = selectedTextArgb;
    this.activation = Objects.requireNonNull(activation, "activation");
    this.drawChrome = drawChrome;
    enabled = true;
    pressed = false;
  }

  public String label() {
    return label;
  }

  /** 替换按钮标签并请求局部重新布局。 */
  public void setLabel(String value) {
    String next = Objects.requireNonNull(value, "value");
    if (label.equals(next)) {
      return;
    }
    label = next;
    textLayout = UiTextLayoutV1.empty();
    invalidateLayout();
  }

  public boolean isEnabled() {
    return enabled;
  }

  /** 设置启用状态；禁用时立即清除未完成的按压。 */
  public void setEnabled(boolean value) {
    if (enabled == value) {
      return;
    }
    enabled = value;
    if (!enabled) {
      pressed = false;
      hovered = false;
    }
    invalidate(bounds());
  }

  public boolean isPressed() {
    return pressed;
  }

  public boolean isSelected() {
    return selected;
  }

  /** 设置选中状态；只改变语义边框和文字强调，不改变布局或动作权限。 */
  public void setSelected(boolean value) {
    if (selected == value) {
      return;
    }
    selected = value;
    invalidate(bounds());
  }

  /** 标记为分段按钮组内部按钮；仅把自身底板内缩，不改变布局或命中区。 */
  void setGrouped(boolean value) {
    if (grouped == value) {
      return;
    }
    grouped = value;
    invalidate(bounds());
  }

  /** 选中底板由父级滑动高亮统一绘制时，按钮只保留选中文字与语义。 */
  void setSelectionFillSuppressed(boolean value) {
    if (selectionFillSuppressed == value) {
      return;
    }
    selectionFillSuppressed = value;
    invalidate(bounds());
  }

  /** 标记为盈亏日历格；使用方向软底与细描边，不复用普通按钮的实心选中态。 */
  void setCalendarCell(boolean value) {
    if (calendarCell == value) {
      return;
    }
    calendarCell = value;
    invalidate(bounds());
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
    textLayout = UiTextLayoutEngineV1.layout(label, textStyle, widthLimit, context);
    int desiredWidth =
        UiBoxes.safeAdd((int) Math.ceil(textLayout.width()), UiBoxes.safeAdd(padding, padding));
    int desiredHeight = UiBoxes.safeAdd(textLayout.height(), UiBoxes.safeAdd(padding, padding));
    return UiSizing.resolve(style(), widthSpec, heightSpec, desiredWidth, desiredHeight);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiBoxes.Box content = UiBoxes.contentBox(assignedBounds, style().padding());
    textLayout =
        UiTextLayoutEngineV1.layout(label, textStyle, Math.max(1, content.width()), context);
  }

  @Override
  public void paint(UiRenderContext context) {
    UiTheme theme = context.theme();
    if (drawChrome) {
      paintSurface(context, theme);
      paintClickPulse(context, theme);
    }
    UiBoxes.Box content = UiBoxes.contentBox(bounds(), style().padding());
    if (!content.isPositive()) {
      return;
    }
    // 水平内边距限制文案宽度，垂直方向按完整按钮高度居中，避免原生 CJK 位图字体被小按钮裁切。
    context.pushClip(
        UiRect.of(content.x(), bounds().y(), content.width(), Math.max(1f, bounds().height())));
    try {
      float y = bounds().y() + Math.max(0f, (bounds().height() - textLayout.height()) * 0.5f);
      int color;
      if (calendarCell) {
        color = calendarTextColor(theme);
      } else if (!enabled) {
        color = theme.colors().mutedText();
      } else if (selected) {
        // 自绘底板的按钮没有 solid 选中chrome，必须使用调用方传入的选中文字色；
        // 否则表格页签/工具项会在浅底上变成不可读的白字。
        if (drawChrome) {
          color = 0xffffffff;
        } else {
          color = selectedTextArgb;
        }
      } else if (hovered
          && (textArgb == theme.colors().mutedText()
              || textArgb == theme.colors().border()
              || textArgb == theme.colors().rail())) {
        color = theme.colors().text();
      } else {
        color = textArgb;
      }
      for (String line : textLayout.lines()) {
        context.drawText(
            line,
            UiRect.of(content.x(), y, content.width(), textStyle.lineHeight()),
            textStyle.fontKey(),
            color,
            enabled ? 1f : 0.72f,
            UiTextAlignment.CENTER);
        y += textStyle.lineHeight() + textStyle.lineGapValue();
      }
    } finally {
      context.popClip();
    }
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      boolean inside = enabled && bounds().contains(event.x(), event.y());
      if (hovered != inside) {
        hovered = inside;
        invalidate(bounds());
      }
      return false;
    }
    if (!enabled) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN
        && bounds().contains(event.x(), event.y())) {
      pressed = true;
      hovered = true;
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP && pressed) {
      boolean activate = bounds().contains(event.x(), event.y());
      pressed = false;
      invalidate(bounds());
      if (activate) {
        clickPulseStartNanos = System.nanoTime();
        activation.activate(this);
      }
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.KEY_DOWN
        && (event.keyCode() == UiInputEventV1.KEY_ENTER
            || event.keyCode() == UiInputEventV1.KEY_SPACE)) {
      clickPulseStartNanos = System.nanoTime();
      activation.activate(this);
      return true;
    }
    return false;
  }

  @Override
  protected void onPointerExit() {
    if (!hovered && !pressed) {
      return;
    }
    hovered = false;
    pressed = false;
    invalidate(bounds());
  }

  @Override
  protected void onPointerCaptureCancelled() {
    if (!pressed) {
      return;
    }
    pressed = false;
    invalidate(bounds());
  }

  private void paintSurface(UiRenderContext context, UiTheme theme) {
    if (calendarCell) {
      paintCalendarSurface(context, theme);
      return;
    }
    UiTheme.Colors colors = theme.colors();
    float radius = UiRoundedGlassPaintV1.controlRadius(context);
    float inset = grouped ? 2f : 0.5f;
    UiRect surface =
        UiRect.of(
            bounds().x() + inset,
            bounds().y() + inset,
            Math.max(1f, bounds().width() - inset * 2f),
            Math.max(1f, bounds().height() - inset * 2f));
    if (!enabled) {
      if (!grouped) {
        UiRoundedGlassPaintV1.fill(context, surface, colors.rail(), 0.42f, radius);
      }
      UiRoundedGlassPaintV1.outline(context, surface, colors.border(), 0.36f, 1f, radius);
      return;
    }
    if (selected) {
      if (selectionFillSuppressed) {
        return;
      }
      // 强选中态：实心蓝（或语义色）圆角块 + 白字，无描边、无高光叠层。
      int fill = selectedFillColor(theme);
      if (pressed) {
        fill = mixRgb(fill, 0xff000000, 0.16f);
      } else if (hovered) {
        fill = mixRgb(fill, 0xffffffff, 0.10f);
      }
      UiRoundedGlassPaintV1.fill(context, surface, fill, 0.97f, radius);
      UiRoundedGlassPaintV1.outline(
          context, surface, mixRgb(fill, 0xff000000, 0.18f), 0.64f, 1f, radius);
      return;
    }
    if (pressed) {
      UiRoundedGlassPaintV1.fill(context, surface, colors.surface(), 0.94f, radius);
      UiRoundedGlassPaintV1.fill(context, surface, colors.focus(), 0.12f, radius);
      UiRoundedGlassPaintV1.outline(context, surface, colors.focus(), 0.68f, 1f, radius);
      return;
    }
    boolean accentText = textArgb == colors.focus() || textArgb == colors.info();
    if (accentText) {
      // 弱选中态（MA/MACD/量等）：淡蓝底 + 蓝字。
      UiRoundedGlassPaintV1.fill(context, surface, textArgb, hovered ? 0.20f : 0.14f, radius);
      UiRoundedGlassPaintV1.outline(
          context, surface, textArgb, hovered ? 0.64f : 0.42f, 1f, radius);
      return;
    }
    boolean mutedText =
        textArgb == colors.mutedText() || textArgb == colors.border() || textArgb == colors.rail();
    if (mutedText) {
      // 凹槽内未选中项保留可辨识的浅色底板；hover 再抬亮并强化边框。
      UiRoundedGlassPaintV1.fill(
          context, surface, colors.surface(), hovered ? 0.96f : 0.58f, radius);
      UiRoundedGlassPaintV1.outline(
          context, surface, colors.border(), hovered ? 0.74f : 0.30f, 1f, radius);
      return;
    }
    boolean neutral = textArgb == colors.text() || textArgb == colors.background();
    if (neutral) {
      UiRoundedGlassPaintV1.fill(
          context, surface, colors.surfaceAlternate(), hovered ? 0.99f : 0.96f, radius);
      UiRoundedGlassPaintV1.outline(
          context,
          surface,
          hovered ? colors.focus() : colors.border(),
          hovered ? 0.72f : 0.82f,
          1f,
          radius);
      return;
    }
    // 语义动作（做多/做空/提醒等）：浅色语义底 + 语义色文字 + 同色克制的边线。
    UiRoundedGlassPaintV1.fill(
        context, surface, colors.surfaceAlternate(), hovered ? 0.98f : 0.94f, radius);
    UiRoundedGlassPaintV1.fill(context, surface, textArgb, hovered ? 0.20f : 0.12f, radius);
    UiRoundedGlassPaintV1.outline(context, surface, textArgb, hovered ? 0.78f : 0.62f, 1f, radius);
  }

  /**
   * 绘制盈亏日历格：有方向的活动日使用浅绿/浅红软底，无活动为中性色，选中日只加强调边框。
   *
   * <p>这里不写死红绿，而是调用活动主题的 `directionalSoftFill` 与语义文字色，因此 LunaLib
   * 交换涨跌配色后日历格和文字一起翻转，且不会与高饱和热力图实块混用同一档表面。
   */
  private void paintCalendarSurface(UiRenderContext context, UiTheme theme) {
    UiTheme.Colors colors = theme.colors();
    float radius = Math.min(9f, UiRoundedGlassPaintV1.controlRadius(context));
    UiRect surface =
        UiRect.of(
            bounds().x() + 1f,
            bounds().y() + 1f,
            Math.max(1f, bounds().width() - 2f),
            Math.max(1f, bounds().height() - 2f));
    boolean positive = textArgb == colors.positive();
    boolean negative = textArgb == colors.negative();
    int fill;
    if (!enabled) {
      fill = mixRgb(colors.surface(), colors.rail(), 0.42f);
    } else if (positive) {
      fill = colors.directionalSoftFill(UiSemanticToneV1.POSITIVE);
    } else if (negative) {
      fill = colors.directionalSoftFill(UiSemanticToneV1.NEGATIVE);
    } else if (textArgb == colors.mutedText()
        || textArgb == colors.border()
        || textArgb == colors.rail()) {
      fill = mixRgb(colors.surface(), colors.rail(), 0.34f);
    } else {
      fill = colors.surfaceAlternate();
    }
    if (pressed) {
      fill = mixRgb(fill, 0xff000000, 0.07f);
    } else if (hovered) {
      fill = mixRgb(fill, 0xffffffff, 0.18f);
    }
    UiRoundedGlassPaintV1.fill(context, surface, fill, 0.98f, radius);
    if (selected) {
      UiRoundedGlassPaintV1.outline(context, surface, colors.focus(), 0.96f, 2f, radius);
    } else if (hovered) {
      UiRoundedGlassPaintV1.outline(context, surface, colors.focus(), 0.62f, 1f, radius);
    } else {
      UiRoundedGlassPaintV1.outline(context, surface, colors.border(), 0.20f, 1f, radius);
    }
  }

  private int calendarTextColor(UiTheme theme) {
    UiTheme.Colors colors = theme.colors();
    if (!enabled) {
      return colors.mutedText();
    }
    if (textArgb == colors.positive()) {
      return colors.positive();
    }
    if (textArgb == colors.negative()) {
      return colors.negative();
    }
    if (textArgb == colors.mutedText()
        || textArgb == colors.border()
        || textArgb == colors.rail()) {
      return colors.mutedText();
    }
    return colors.text();
  }

  private int selectedFillColor(UiTheme theme) {
    UiTheme.Colors colors = theme.colors();
    if (selectedTextArgb == colors.positive()) {
      return colors.positive();
    }
    if (selectedTextArgb == colors.negative()) {
      return colors.negative();
    }
    if (selectedTextArgb == colors.warning()) {
      return colors.warning();
    }
    return colors.focus();
  }

  private static int mixRgb(int fromArgb, int toArgb, float amount) {
    float ratio = Math.max(0f, Math.min(1f, amount));
    int fromRed = (fromArgb >> 16) & 0xFF;
    int fromGreen = (fromArgb >> 8) & 0xFF;
    int fromBlue = fromArgb & 0xFF;
    int toRed = (toArgb >> 16) & 0xFF;
    int toGreen = (toArgb >> 8) & 0xFF;
    int toBlue = toArgb & 0xFF;
    int red = Math.max(0, Math.min(255, Math.round(fromRed + (toRed - fromRed) * ratio)));
    int green = Math.max(0, Math.min(255, Math.round(fromGreen + (toGreen - fromGreen) * ratio)));
    int blue = Math.max(0, Math.min(255, Math.round(fromBlue + (toBlue - fromBlue) * ratio)));
    return 0xff000000 | (red << 16) | (green << 8) | blue;
  }

  private void paintClickPulse(UiRenderContext context, UiTheme theme) {
    if (clickPulseStartNanos == Long.MIN_VALUE) {
      return;
    }
    long elapsed = context.animationTimeNanos() - clickPulseStartNanos;
    if (elapsed < 0L || elapsed >= CLICK_PULSE_NANOS) {
      return;
    }
    float progress = elapsed / (float) CLICK_PULSE_NANOS;
    float fade = 1f - progress;
    float radius = UiRoundedGlassPaintV1.controlRadius(context);
    float inset = grouped ? 2.5f : 1f;
    UiRect surface =
        UiRect.of(
            bounds().x() + inset,
            bounds().y() + inset,
            Math.max(1f, bounds().width() - inset * 2f),
            Math.max(1f, bounds().height() - inset * 2f));
    UiRoundedGlassPaintV1.fill(
        context,
        surface,
        selected ? 0xffffffff : theme.colors().focus(),
        fade * (selected ? 0.20f : 0.12f),
        radius);
  }

  @Override
  boolean hasTransientAnimation(long nowNanos) {
    if (clickPulseStartNanos == Long.MIN_VALUE) {
      return false;
    }
    long elapsed = nowNanos - clickPulseStartNanos;
    return elapsed >= 0L && elapsed < CLICK_PULSE_NANOS;
  }
}
