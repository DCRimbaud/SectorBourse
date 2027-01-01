/*
 * 职责：把 TextInputStateV1 绘制为 retained 单行输入框，并处理选区、光标、剪贴板与键盘事件。
 * 输入/输出：纯 Java 编辑状态和剪贴板端口输出焦点节点；文本变化、确认与取消通过回调通知宿主。
 * 不变量：光标和选区始终来自同一个 Unicode code point 状态；渲染文本和绘制光标使用相同测量。
 * 边界：不解析金额、数量或业务值，不读取游戏 API，不使用 TextFieldAPI 或 LabelAPI。
 * 失败语义：剪贴板读写异常只忽略该次操作；禁用或非焦点节点不接受编辑。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;
import java.util.function.Consumer;
import org.sectorbourse.ui.TextInputStateV1;

/** 运行时与 Java2D 示意共用的自绘单行输入框。 */
public final class TradingTextFieldV1 extends UiNode {
  /** 宿主剪贴板端口；framework 本身不依赖 AWT 或游戏窗口。 */
  public interface ClipboardPort {
    /** 读取纯文本；无内容时返回空串。 */
    String readText();

    /** 写入纯文本；失败由端口自行吞掉或抛出，由节点按失败封闭处理。 */
    void writeText(String text);
  }

  private static final ClipboardPort NO_CLIPBOARD =
      new ClipboardPort() {
        @Override
        public String readText() {
          return "";
        }

        @Override
        public void writeText(String text) {
          return;
        }
      };
  private static final int HORIZONTAL_PADDING = 7;
  private static final int DEFAULT_WIDTH = 180;
  private static final int DEFAULT_HEIGHT = 32;
  private static final long CARET_BLINK_NANOS = 420_000_000L;

  private final TextInputStateV1 state;
  private final String emptyDisplay;
  private final UiTextStyle textStyle;
  private final ClipboardPort clipboard;
  private final Consumer<String> changed;
  private final Consumer<String> submitted;
  private final Runnable cancelled;
  private final int trailingPadding;
  private String editBaseline;
  private boolean enabled;
  private boolean draggingSelection;
  private UiTextMeasureContext measureContext = UiTextMeasureContext.FALLBACK;
  private int visibleStart;
  private int visibleEnd;

  /** 创建使用空剪贴板端口的单行输入框。 */
  public TradingTextFieldV1(
      UiStyle style,
      TextInputStateV1 state,
      String emptyDisplay,
      UiTextStyle textStyle,
      Consumer<String> changed,
      Consumer<String> submitted,
      Runnable cancelled) {
    this(
        style,
        state,
        emptyDisplay,
        textStyle,
        NO_CLIPBOARD,
        changed,
        submitted,
        cancelled,
        true,
        0);
  }

  /** 创建使用空剪贴板端口且显式指定初始启用状态的单行输入框。 */
  public TradingTextFieldV1(
      UiStyle style,
      TextInputStateV1 state,
      String emptyDisplay,
      UiTextStyle textStyle,
      Consumer<String> changed,
      Consumer<String> submitted,
      Runnable cancelled,
      boolean initiallyEnabled) {
    this(
        style,
        state,
        emptyDisplay,
        textStyle,
        NO_CLIPBOARD,
        changed,
        submitted,
        cancelled,
        initiallyEnabled,
        0);
  }

  /** 创建带显式剪贴板端口与初始启用状态的单行输入框。 */
  public TradingTextFieldV1(
      UiStyle style,
      TextInputStateV1 state,
      String emptyDisplay,
      UiTextStyle textStyle,
      ClipboardPort clipboard,
      Consumer<String> changed,
      Consumer<String> submitted,
      Runnable cancelled,
      boolean initiallyEnabled) {
    this(
        style,
        state,
        emptyDisplay,
        textStyle,
        clipboard,
        changed,
        submitted,
        cancelled,
        initiallyEnabled,
        0);
  }

  /**
   * 创建可在右侧预留单位后缀空间的输入框。
   *
   * <p>trailingPadding 只缩小文本编辑区域，不改变外框命中与背景绘制，因此父级可在同一外框内 绘制 “cr” 等单位，而光标和选择不会压到后缀上。
   */
  public TradingTextFieldV1(
      UiStyle style,
      TextInputStateV1 state,
      String emptyDisplay,
      UiTextStyle textStyle,
      ClipboardPort clipboard,
      Consumer<String> changed,
      Consumer<String> submitted,
      Runnable cancelled,
      boolean initiallyEnabled,
      int trailingPadding) {
    super(style);
    this.state = Objects.requireNonNull(state, "state");
    this.emptyDisplay = Objects.requireNonNull(emptyDisplay, "emptyDisplay");
    this.textStyle = Objects.requireNonNull(textStyle, "textStyle");
    this.clipboard = Objects.requireNonNull(clipboard, "clipboard");
    this.changed = Objects.requireNonNull(changed, "changed");
    this.submitted = Objects.requireNonNull(submitted, "submitted");
    this.cancelled = Objects.requireNonNull(cancelled, "cancelled");
    if (trailingPadding < 0) {
      throw new IllegalArgumentException("trailingPadding must not be negative");
    }
    this.trailingPadding = trailingPadding;
    editBaseline = state.text();
    enabled = initiallyEnabled;
    visibleStart = 0;
    visibleEnd = state.codePointCount();
  }

  public String text() {
    return state.text();
  }

  public boolean isEnabled() {
    return enabled;
  }

  public boolean isFocused() {
    return state.focused();
  }

  /** 返回当前是否正在拖选文本；数据链观察器只在该交互真实闭合时记录输入动作。 */
  boolean isDraggingSelection() {
    return draggingSelection;
  }

  @Override
  boolean hasTransientAnimation(long nowNanos) {
    return enabled && state.focused();
  }

  @Override
  protected void onPointerCaptureCancelled() {
    draggingSelection = false;
  }

  public void setEnabled(boolean value) {
    if (enabled == value) {
      return;
    }
    enabled = value;
    if (!enabled) {
      state.blur();
      draggingSelection = false;
    }
    invalidate(bounds());
  }

  /** 程序化替换文本并把光标移到末尾；不触发用户变化回调。 */
  public void setText(String value) {
    state.selectAll();
    state.replaceSelection(value == null ? "" : value);
    state.moveCursorEnd(false);
    editBaseline = state.text();
    invalidate(bounds());
  }

  /** 清空当前文本并通知宿主；程序化调用保持原焦点状态。 */
  public boolean clearText() {
    if (!enabled) {
      return false;
    }
    boolean wasFocused = state.focused();
    if (!wasFocused) {
      state.focusAtEnd();
    }
    boolean changedText = state.clear();
    if (!wasFocused) {
      state.blur();
    }
    if (!changedText) {
      return false;
    }
    changed.accept(state.text());
    editBaseline = state.text();
    invalidate(bounds());
    return true;
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    measureContext = context == null ? UiTextMeasureContext.FALLBACK : context;
    int desiredWidth = style().hasFixedWidth() ? style().fixedWidth() : DEFAULT_WIDTH;
    int desiredHeight = style().hasFixedHeight() ? style().fixedHeight() : DEFAULT_HEIGHT;
    return UiSizing.resolve(style(), widthSpec, heightSpec, desiredWidth, desiredHeight);
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    measureContext = context == null ? UiTextMeasureContext.FALLBACK : context;
  }

  @Override
  protected void onFocusChanged(boolean focused) {
    boolean changedState = focused ? state.focusAtEnd() : state.blur();
    editBaseline = state.text();
    draggingSelection = false;
    if (changedState) {
      invalidate(bounds());
    }
  }

  @Override
  protected boolean usesRootFocusRing() {
    return false;
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    int edge = !enabled ? colors.mutedText() : state.focused() ? colors.focus() : colors.border();
    float radius = UiRoundedGlassPaintV1.controlRadius(context);
    // 输入框是凹进壳体的结构：暗结构外圈完整包边，再把真实输入面缩进一层，不再额外描一条 1px 线。
    // 焦点只改变外圈混色，不增加几何尺寸，因此文字、光标和命中矩形都保持原来的坐标。
    UiRoundedGlassPaintV1.fillRecessedControl(
        context,
        bounds(),
        colors.surfaceAlternate(),
        !enabled ? 0.44f : state.focused() ? 0.96f : 0.74f,
        radius,
        enabled ? edge : 0);
    // 输入框的垂直裁剪框必须容纳当前字体真实字形带，再在剩余高度里居中；
    // 固定上下各 5px 会把 24px 搜索框压成 14px，默认 18px 中文字形必然被削顶削底。
    int inputLineHeight = UiTextLayoutEngineV1.lineHeight(textStyle, context);
    float contentHeight = Math.min(bounds().height(), Math.max(1f, inputLineHeight));
    float verticalPadding = Math.max(0f, (bounds().height() - contentHeight) * 0.5f);
    UiRect content =
        UiRect.of(
            bounds().x() + HORIZONTAL_PADDING,
            bounds().y() + verticalPadding,
            Math.max(1f, bounds().width() - HORIZONTAL_PADDING * 2f - trailingPadding),
            contentHeight);
    updateVisibleWindow(context, content.width());
    context.pushClip(content);
    try {
      paintSelection(context, content);
      String value = state.text();
      // 空值占位提示也按可用宽度收缩，避免大字号下文字越出输入框边界。
      String display =
          value.isEmpty()
              ? fitEmptyDisplay(context, emptyDisplay, content.width())
              : visibleText(value);
      int textColor =
          !enabled ? colors.mutedText() : value.isEmpty() ? colors.mutedText() : colors.text();
      context.drawText(
          display,
          content,
          textStyle.fontKey(),
          textColor,
          enabled ? 1f : 0.72f,
          textStyle.alignment());
      paintCaret(context, content);
    } finally {
      context.popClip();
    }
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (!enabled) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN
        && bounds().contains(event.x(), event.y())) {
      draggingSelection = true;
      state.focusAtEnd();
      moveCursorToPointer(event.x(), event.hasModifier(UiInputEventV1.MODIFIER_SHIFT));
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE && draggingSelection) {
      if (!event.primaryButtonDown()) {
        draggingSelection = false;
        invalidate(bounds());
        return true;
      }
      moveCursorToPointer(event.x(), true);
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP && draggingSelection) {
      draggingSelection = false;
      moveCursorToPointer(event.x(), true);
      invalidate(bounds());
      return true;
    }
    if (event.kind() != UiInputEventV1.Kind.KEY_DOWN || !state.focused()) {
      return false;
    }
    return handleKey(event);
  }

  private boolean handleKey(UiInputEventV1 event) {
    int key = event.keyCode();
    boolean control = event.hasModifier(UiInputEventV1.MODIFIER_CONTROL);
    boolean shift = event.hasModifier(UiInputEventV1.MODIFIER_SHIFT);
    boolean alt = event.hasModifier(UiInputEventV1.MODIFIER_ALT);
    if (key == UiInputEventV1.KEY_ENTER) {
      String value = state.text();
      submitted.accept(value);
      editBaseline = value;
      return true;
    }
    if (key == UiInputEventV1.KEY_ESCAPE) {
      state.selectAll();
      state.replaceSelection(editBaseline == null ? "" : editBaseline);
      state.moveCursorEnd(false);
      invalidate(bounds());
      cancelled.run();
      return true;
    }
    if (control && key == UiInputEventV1.KEY_A) {
      state.selectAll();
      invalidate(bounds());
      return true;
    }
    if (control && key == UiInputEventV1.KEY_C) {
      copySelection();
      return true;
    }
    if (control && key == UiInputEventV1.KEY_X) {
      if (copySelection() && state.replaceSelection("")) {
        changed.accept(state.text());
        invalidate(bounds());
      }
      return true;
    }
    if (control && key == UiInputEventV1.KEY_V) {
      pasteClipboard();
      return true;
    }
    if (key == UiInputEventV1.KEY_BACKSPACE) {
      if (state.backspace()) {
        changed.accept(state.text());
        invalidate(bounds());
      }
      return true;
    }
    if (key == UiInputEventV1.KEY_DELETE) {
      if (state.delete()) {
        changed.accept(state.text());
        invalidate(bounds());
      }
      return true;
    }
    if (key == UiInputEventV1.KEY_LEFT) {
      state.moveCursor(-1, shift);
      invalidate(bounds());
      return true;
    }
    if (key == UiInputEventV1.KEY_RIGHT) {
      state.moveCursor(1, shift);
      invalidate(bounds());
      return true;
    }
    if (key == UiInputEventV1.KEY_HOME || key == UiInputEventV1.KEY_UP) {
      state.moveCursorHome(shift);
      invalidate(bounds());
      return true;
    }
    if (key == UiInputEventV1.KEY_END || key == UiInputEventV1.KEY_DOWN) {
      state.moveCursorEnd(shift);
      invalidate(bounds());
      return true;
    }
    if (control || alt) {
      return true;
    }
    int typedCodePoint = event.typedCodePoint();
    if (typedCodePoint == 0) {
      return false;
    }
    String typed = new String(Character.toChars(typedCodePoint));
    if (state.insertText(typed)) {
      changed.accept(state.text());
      invalidate(bounds());
    }
    return true;
  }

  private void pasteClipboard() {
    String value;
    try {
      value = clipboard.readText();
    } catch (RuntimeException | LinkageError failure) {
      return;
    }
    if (value == null || value.isEmpty()) {
      return;
    }
    if (state.insertText(value)) {
      changed.accept(state.text());
      invalidate(bounds());
    }
  }

  private boolean copySelection() {
    String selected = state.selectedText();
    if (selected.isEmpty()) {
      return false;
    }
    try {
      clipboard.writeText(selected);
      return true;
    } catch (RuntimeException | LinkageError failure) {
      return false;
    }
  }

  private void moveCursorToPointer(float pointerX, boolean extendSelection) {
    UiRect content = contentBounds();
    float localX = Math.max(0f, Math.min(content.width(), pointerX - content.x()));
    String text = state.text();
    int total = text.codePointCount(0, text.length());
    int best = visibleStart;
    float bestDistance = Float.MAX_VALUE;
    for (int index = visibleStart; index <= visibleEnd; index++) {
      int startOffset = text.offsetByCodePoints(0, visibleStart);
      int endOffset = text.offsetByCodePoints(0, index);
      float width =
          measureContext.textWidth(text.substring(startOffset, endOffset), textStyle.fontKey());
      float distance = Math.abs(localX - width);
      if (distance < bestDistance) {
        bestDistance = distance;
        best = index;
      }
    }
    state.setCursor(Math.max(0, Math.min(total, best)), extendSelection);
  }

  private void updateVisibleWindow(UiRenderContext context, float contentWidth) {
    String text = state.text();
    int total = text.codePointCount(0, text.length());
    visibleStart = 0;
    visibleEnd = total;
    if (text.isEmpty() || context.textWidth(text, textStyle.fontKey()) <= contentWidth) {
      return;
    }
    int cursor = state.cursorCodePointIndex();
    int start = 0;
    while (start < cursor) {
      start++;
      String candidate = substringByCodePoints(text, start, total);
      if (context.textWidth(candidate, textStyle.fontKey()) <= Math.max(1f, contentWidth - 8f)) {
        break;
      }
    }
    visibleStart = start;
    int end = total;
    while (end > cursor) {
      String candidate = substringByCodePoints(text, visibleStart, end);
      if (context.textWidth(candidate, textStyle.fontKey()) <= contentWidth) {
        break;
      }
      end--;
    }
    visibleEnd = Math.max(cursor, end);
  }

  private String fitEmptyDisplay(UiRenderContext context, String text, float maximumWidth) {
    if (text == null
        || text.isEmpty()
        || context.textWidth(text, textStyle.fontKey()) <= maximumWidth) {
      return text == null ? "" : text;
    }
    String ellipsis = "...";
    if (context.textWidth(ellipsis, textStyle.fontKey()) > maximumWidth) {
      return "";
    }
    int end = text.length();
    while (end > 0) {
      end = text.offsetByCodePoints(end, -1);
      String candidate = text.substring(0, end) + ellipsis;
      if (context.textWidth(candidate, textStyle.fontKey()) <= maximumWidth) {
        return candidate;
      }
    }
    return ellipsis;
  }

  private void paintSelection(UiRenderContext context, UiRect content) {
    if (!state.hasSelection()) {
      return;
    }
    String text = state.text();
    int start = Math.max(visibleStart, state.selectionStart());
    int end = Math.min(visibleEnd, state.selectionEnd());
    if (start >= end) {
      return;
    }
    float startWidth =
        measureContext.textWidth(
            substringByCodePoints(text, visibleStart, start), textStyle.fontKey());
    float endWidth =
        measureContext.textWidth(
            substringByCodePoints(text, visibleStart, end), textStyle.fontKey());
    context.fill(
        UiRect.of(
            content.x() + startWidth,
            content.y(),
            Math.max(1f, endWidth - startWidth),
            content.height()),
        context.theme().colors().focus(),
        0.34f);
  }

  private void paintCaret(UiRenderContext context, UiRect content) {
    if (!state.focused()
        || Math.floorDiv(context.animationTimeNanos(), CARET_BLINK_NANOS) % 2L != 0L) {
      return;
    }
    String text = state.text();
    int cursor = Math.max(visibleStart, Math.min(visibleEnd, state.cursorCodePointIndex()));
    float cursorX =
        measureContext.textWidth(
            substringByCodePoints(text, visibleStart, cursor), textStyle.fontKey());
    float x = content.x() + Math.min(content.width() - 1f, Math.max(0f, cursorX));
    context.fill(
        UiRect.of(x, content.y(), 1.5f, content.height()), context.theme().colors().focus(), 0.94f);
  }

  private UiRect contentBounds() {
    return UiRect.of(
        bounds().x() + HORIZONTAL_PADDING,
        bounds().y() + 5f,
        Math.max(1f, bounds().width() - HORIZONTAL_PADDING * 2f - trailingPadding),
        Math.max(1f, bounds().height() - 10f));
  }

  private String visibleText(String value) {
    return substringByCodePoints(value, visibleStart, visibleEnd);
  }

  private static String substringByCodePoints(String value, int start, int end) {
    int safeStart = Math.max(0, Math.min(value.codePointCount(0, value.length()), start));
    int safeEnd = Math.max(safeStart, Math.min(value.codePointCount(0, value.length()), end));
    int startOffset = value.offsetByCodePoints(0, safeStart);
    int endOffset = value.offsetByCodePoints(0, safeEnd);
    return value.substring(startOffset, endOffset);
  }
}
