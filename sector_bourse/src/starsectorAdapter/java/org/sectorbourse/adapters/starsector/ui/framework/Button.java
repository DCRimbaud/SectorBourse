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

  /** 按钮外轮廓；所有文本按钮统一使用飞船装甲切角。 */
  public enum ContourV1 {
    SPACECRAFT
  }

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
  private ContourV1 contour = ContourV1.SPACECRAFT;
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

  /**
   * 选中底板由父级滑动高亮统一绘制时，按钮只保留选中文字与语义。
   *
   * <p>当前父级统一用 {@link UiTheme.Colors#focus()} 实色绘制该选中底板，因此本按钮会跳过自己的选中面， 并按同一 focus
   * 底色复算文字对比度；调用方若改用其他父级底板颜色，必须同步更新该契约，避免文字和底板错配。
   */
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

  /**
   * 设置按钮外轮廓。
   *
   * <p>当前唯一合法轮廓是切角装甲；保留该方法用于调用方显式声明轮廓契约，并让未来新增轮廓时仍经过 同一处校验与失效通知。按钮的测量、命中、焦点以及禁用契约不因轮廓声明改变。
   */
  public void setContour(ContourV1 value) {
    ContourV1 next = Objects.requireNonNull(value, "contour");
    if (contour == next) {
      return;
    }
    contour = next;
    invalidate(bounds());
  }

  public ContourV1 contour() {
    return contour;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    // 装甲底板会吃掉节点两侧约 2–3.5px，文本可用宽度必须按最大内边距计算；
    // 垂直方向仍沿用调用方声明的 padding，避免固定高度按钮被二次压缩。
    int horizontalPadding = horizontalContentInset();
    int verticalPadding = style().padding();
    int widthLimit = UiBoxes.horizontalContentLimit(widthSpec, horizontalPadding);
    textLayout = UiTextLayoutEngineV1.layout(label, textStyle, widthLimit, context);
    int desiredWidth =
        UiBoxes.safeAdd(
            (int) Math.ceil(textLayout.width()),
            UiBoxes.safeAdd(horizontalPadding, horizontalPadding));
    int desiredHeight =
        UiBoxes.safeAdd(textLayout.height(), UiBoxes.safeAdd(verticalPadding, verticalPadding));
    return UiSizing.resolve(style(), widthSpec, heightSpec, desiredWidth, desiredHeight);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiBoxes.Box content = UiBoxes.horizontalContentBox(assignedBounds, horizontalContentInset());
    textLayout =
        UiTextLayoutEngineV1.layout(label, textStyle, Math.max(1, content.width()), context);
  }

  @Override
  public void paint(UiRenderContext context) {
    UiTheme theme = context.theme();
    // 选中项若已由父级滑动高亮统一绘制装甲底板，按钮自身不能再画一遍选中面；
    // 否则两层半透明/实心轮廓错开 0.5–1px，会在实机缩放后形成玩家看到的“双线便签框”。
    if (drawChrome && !selectionSurfaceSuppressed()) {
      paintSurface(context, theme);
    }
    if (drawChrome) {
      paintClickPulse(context, theme);
    }
    UiBoxes.Box content = UiBoxes.horizontalContentBox(bounds(), horizontalContentInset());
    if (!content.isPositive()) {
      return;
    }
    // 水平内边距限制文案宽度，垂直方向按完整按钮高度居中，避免原生 CJK 位图字体被小按钮裁切。
    context.pushClip(
        UiRect.of(content.x(), bounds().y(), content.width(), Math.max(1f, bounds().height())));
    try {
      float y = bounds().y() + Math.max(0f, (bounds().height() - textLayout.height()) * 0.5f);
      int color;
      int textSurface = textSurfaceFill(theme);
      if (calendarCell) {
        color = calendarTextColor(theme, textSurface);
      } else if (!enabled) {
        color = theme.colors().mutedText();
      } else if (selected) {
        // 自绘底板的按钮没有 solid 选中chrome，必须使用调用方传入的选中文字色；
        // 有实心底板时统一根据实际填充自动选择黑字或白字，不能写死为白色。
        if (drawChrome) {
          color = theme.colors().inkFor(textSurface);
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
      color = theme.colors().readableText(color, textSurface);
      for (String line : textLayout.lines()) {
        context.drawText(
            line,
            UiRect.of(content.x(), y, content.width(), textLayout.lineHeight()),
            textStyle.fontKey(),
            color,
            enabled ? 1f : 0.72f,
            UiTextAlignment.CENTER);
        y += textLayout.lineStep();
      }
    } finally {
      context.popClip();
    }
  }

  /**
   * 返回当前按钮文本实际使用的水平安全边距。
   *
   * <p>绘制装甲底板的按钮不能让调用方传入的 0–4px 内边距直接决定文字边界，否则共享三层实心
   * 环带会侵入字形安全区，长中文、英文和数字在缩放后尤其容易压框。无底板按钮由父级负责背景和边距， 因此继续完全尊重调用方 padding，不改变叠层命中控件的透明几何。
   */
  private int horizontalContentInset() {
    int requested = style().padding();
    return drawChrome ? Math.max(requested, UiBoxes.ARMOR_TEXT_INSET) : requested;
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
    paintSpacecraftSurface(context, theme);
  }

  /**
   * 绘制共享按钮的实体切角装甲面。
   *
   * <p>外轮廓、内倒角和真实面层由 {@link UiRoundedGlassPaintV1#fillArmorControl} 以三层连续实心凸八边形完成，
   * 不再用“平涂加一条细框”冒充层次。禁用、选中、按压、强调、中性和语义动作只改变面层颜色与外圈强调混色，
   * 文字仍叠在同一个面层色上计算对比度；切角随按钮高度夹紧，因此英文长文案与紧凑视口下几何不会自交。
   */
  private void paintSpacecraftSurface(UiRenderContext context, UiTheme theme) {
    UiTheme.Colors colors = theme.colors();
    UiRect surface =
        UiRect.of(
            bounds().x() + 0.5f,
            bounds().y() + 0.5f,
            Math.max(1f, bounds().width() - 1f),
            Math.max(1f, bounds().height() - 1f));
    float large = Math.max(2f, Math.min(8.5f, surface.height() * 0.30f));
    float small = Math.max(1f, Math.min(2.8f, large * 0.32f));
    int fill = spacecraftSurfaceFill(theme);
    int rimAccent = colors.focus();
    float rimAccentOpacity;
    if (!enabled) {
      rimAccent = colors.border();
      rimAccentOpacity = 0f;
    } else if (selected) {
      rimAccentOpacity = 0.20f;
    } else if (pressed) {
      rimAccentOpacity = 0.08f;
    } else if (textArgb == colors.focus() || textArgb == colors.info()) {
      rimAccentOpacity = hovered ? 0.34f : 0.12f;
    } else if (textArgb == colors.mutedText()
        || textArgb == colors.border()
        || textArgb == colors.rail()) {
      rimAccentOpacity = hovered ? 0.32f : colors.isDarkMode() ? 0.10f : 0.04f;
    } else if (textArgb == colors.text() || textArgb == colors.background()) {
      rimAccentOpacity = hovered ? 0.34f : colors.isDarkMode() ? 0.10f : 0.04f;
    } else {
      rimAccent = textArgb;
      rimAccentOpacity = hovered ? 0.42f : 0.22f;
    }
    UiRoundedGlassPaintV1.fillArmorControl(
        context,
        surface,
        large,
        small,
        large,
        small,
        fill,
        enabled ? 0.98f : 0.88f,
        rimAccent,
        rimAccentOpacity);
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
    int fill = calendarSurfaceFill(theme);
    UiRoundedGlassPaintV1.fillArmor(context, surface, fill, 0.98f, radius);
    if (selected) {
      UiRoundedGlassPaintV1.outlineArmor(context, surface, colors.focus(), 0.96f, 2f, radius);
    } else if (hovered) {
      UiRoundedGlassPaintV1.outlineArmor(context, surface, colors.focus(), 0.62f, 1f, radius);
    } else {
      UiRoundedGlassPaintV1.outlineArmor(context, surface, colors.border(), 0.20f, 1f, radius);
    }
  }

  private int calendarTextColor(UiTheme theme, int fill) {
    UiTheme.Colors colors = theme.colors();
    if (!enabled) {
      return colors.readableText(colors.mutedText(), fill);
    }
    if (textArgb == colors.positive()) {
      return colors.directionalText(UiSemanticToneV1.POSITIVE, fill);
    }
    if (textArgb == colors.negative()) {
      return colors.directionalText(UiSemanticToneV1.NEGATIVE, fill);
    }
    if (textArgb == colors.mutedText()
        || textArgb == colors.border()
        || textArgb == colors.rail()) {
      return colors.readableText(colors.mutedText(), fill);
    }
    return colors.readableText(colors.text(), fill);
  }

  private int selectedSurfaceFill(UiTheme theme) {
    int fill = selectedFillColor(theme);
    if (pressed) {
      return mixRgb(fill, 0xff000000, 0.16f);
    }
    return hovered ? mixRgb(fill, 0xffffffff, 0.10f) : fill;
  }

  /** 强调按钮在深色主题使用原版暗青实体面，浅色主题保留轻量蓝灰底。 */
  private int accentButtonFill(UiTheme theme, boolean isHovered) {
    UiTheme.Colors colors = theme.colors();
    int fill =
        colors.isDarkMode()
            ? mixRgb(colors.surface(), colors.primaryAction(), 0.42f)
            : mixRgb(colors.surface(), colors.primaryAction(), 0.15f);
    return isHovered ? mixRgb(fill, colors.focus(), colors.isDarkMode() ? 0.12f : 0.06f) : fill;
  }

  /** 普通/未选中按钮的暗青底；深色主题里所有页签和按钮都能形成连续装甲带。 */
  private int neutralButtonFill(UiTheme theme, boolean isHovered) {
    UiTheme.Colors colors = theme.colors();
    if (!colors.isDarkMode()) {
      // 浅色面板本身是纯白；普通按钮必须保留明确的冷蓝灰底，否则实机里会像没有上色的白块。
      int fill = mixRgb(colors.surface(), colors.primaryAction(), 0.12f);
      return isHovered ? mixRgb(fill, colors.focus(), 0.07f) : fill;
    }
    int fill = mixRgb(colors.surface(), colors.primaryAction(), 0.16f);
    return isHovered ? mixRgb(fill, colors.focus(), 0.08f) : fill;
  }

  private int pressedButtonFill(UiTheme theme) {
    UiTheme.Colors colors = theme.colors();
    return colors.isDarkMode()
        ? mixRgb(colors.primaryAction(), 0xff000000, 0.12f)
        : mixRgb(colors.surface(), colors.primaryAction(), 0.22f);
  }

  private int spacecraftSurfaceFill(UiTheme theme) {
    UiTheme.Colors colors = theme.colors();
    if (!enabled) {
      return colors.surfaceAlternate();
    }
    if (selected) {
      return selectedSurfaceFill(theme);
    }
    if (pressed) {
      return pressedButtonFill(theme);
    }
    if (textArgb == colors.focus() || textArgb == colors.info()) {
      return accentButtonFill(theme, hovered);
    }
    if (textArgb == colors.mutedText()
        || textArgb == colors.border()
        || textArgb == colors.rail()
        || textArgb == colors.text()
        || textArgb == colors.background()) {
      return neutralButtonFill(theme, hovered);
    }
    // 语义动作直接一次预混成不透明面，避免透明色再叠一层产生“便签套便签”的双边界。
    return mixRgb(colors.surface(), textArgb, hovered ? 0.20f : 0.12f);
  }

  private int calendarSurfaceFill(UiTheme theme) {
    UiTheme.Colors colors = theme.colors();
    boolean positive = textArgb == colors.positive();
    boolean negative = textArgb == colors.negative();
    int fill;
    if (!enabled) {
      fill = mixRgb(UiRoundedGlassPaintV1.grooveFill(colors), colors.surface(), 0.42f);
    } else if (positive) {
      fill = colors.directionalSoftFill(UiSemanticToneV1.POSITIVE);
    } else if (negative) {
      fill = colors.directionalSoftFill(UiSemanticToneV1.NEGATIVE);
    } else if (textArgb == colors.mutedText()
        || textArgb == colors.border()
        || textArgb == colors.rail()) {
      fill = UiRoundedGlassPaintV1.grooveFill(colors);
    } else {
      fill = colors.surfaceAlternate();
    }
    if (pressed) {
      return mixRgb(fill, 0xff000000, 0.07f);
    }
    return hovered ? mixRgb(fill, 0xffffffff, 0.18f) : fill;
  }

  /** 返回当前按钮文字实际叠放的表面色；所有文字最终都要在这上面复算对比度。 */
  private int textSurfaceFill(UiTheme theme) {
    UiTheme.Colors colors = theme.colors();
    if (selectionSurfaceSuppressed()) {
      // 父级滑动高亮统一用 focus 色绘制被抑制的选中底板，文字必须按同一块底色复算。
      return colors.focus();
    }
    if (!drawChrome) {
      // 少数分段页签由父节点绘制装甲轨道；文字必须按轨道实际底色复算对比度。
      if (selected && selectedTextArgb == colors.inkFor(colors.primaryAction())) {
        return colors.primaryAction();
      }
      return UiRoundedGlassPaintV1.grooveFill(colors);
    }
    if (calendarCell) {
      return calendarSurfaceFill(theme);
    }
    return spacecraftSurfaceFill(theme);
  }

  /** 仅当按钮自己拥有 chrome 且父级明确接管选中底板时，才跳过自身的选中实心面。 */
  private boolean selectionSurfaceSuppressed() {
    return drawChrome && selected && selectionFillSuppressed;
  }

  private int selectedFillColor(UiTheme theme) {
    UiTheme.Colors colors = theme.colors();
    if (selectedTextArgb == colors.positive()) {
      return colors.directionalDataFill(UiSemanticToneV1.POSITIVE);
    }
    if (selectedTextArgb == colors.negative()) {
      return colors.directionalDataFill(UiSemanticToneV1.NEGATIVE);
    }
    if (selectedTextArgb == colors.warning()) {
      return colors.warning();
    }
    return colors.primaryAction();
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
    float inset = grouped ? 2.5f : 1f;
    UiRect surface =
        UiRect.of(
            bounds().x() + inset,
            bounds().y() + inset,
            Math.max(1f, bounds().width() - inset * 2f),
            Math.max(1f, bounds().height() - inset * 2f));
    int pulse = selected ? 0xffffffff : theme.colors().focus();
    float opacity = fade * (selected ? 0.20f : 0.12f);
    float large = Math.max(2f, Math.min(7f, surface.height() * 0.22f));
    float small = Math.max(1f, Math.min(3f, large * 0.45f));
    UiRoundedGlassPaintV1.fillChamfered(
        context, surface, large, small, large, small, pulse, opacity);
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
