/*
 * 职责：把 TextInputStateV1 绘制为单行输入框，并直接适配 Starsector 鼠标与键盘事件。
 * 输入输出：位置、测量 Tooltip、文本标签和 InputEventAPI 输入；文本变化、确认与取消通过回调输出。
 * 不变量：同一事件只由主工作台转发一次，焦点、选区、光标和标签始终来自同一个状态对象。
 * 边界：不解析金额或数量，不读取运行时，不调用 TextFieldAPI 或其他动态字体文本控件。
 * 失败语义：剪贴板或测量失败时只忽略对应动作，保持编辑状态和主界面继续运行。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.campaign.BaseCustomUIPanelPlugin;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import java.awt.Color;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.util.Objects;
import java.util.function.Supplier;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
import org.sectorbourse.ui.TextInputStateV1;

/** 不依赖引擎文本框的单行输入绘制与事件适配器。 */
final class TextInputFieldPluginV1 extends BaseCustomUIPanelPlugin {
  private static final float HORIZONTAL_PADDING = 7f;
  private static final long CARET_BLINK_NANOS = 420_000_000L;

  private final TextInputStateV1 state;
  private final Supplier<String> emptyDisplay;
  private final Color textColor;
  private final Color mutedColor;
  private final Color panelColor;
  private final Color edgeColor;
  private final Color accentColor;
  private final Color selectionColor;
  private final Runnable changed;
  private final Runnable submitted;
  private final Runnable cancelled;

  private PositionAPI position;
  private TooltipMakerAPI measure;
  private LabelAPI label;
  private boolean draggingSelection;
  private float lastPointerX;

  TextInputFieldPluginV1(
      TextInputStateV1 state,
      Supplier<String> emptyDisplay,
      Color textColor,
      Color mutedColor,
      Color panelColor,
      Color edgeColor,
      Color accentColor,
      Color selectionColor,
      Runnable changed,
      Runnable submitted,
      Runnable cancelled) {
    this.state = Objects.requireNonNull(state, "state");
    this.emptyDisplay = Objects.requireNonNull(emptyDisplay, "emptyDisplay");
    this.textColor = Objects.requireNonNull(textColor, "textColor");
    this.mutedColor = Objects.requireNonNull(mutedColor, "mutedColor");
    this.panelColor = Objects.requireNonNull(panelColor, "panelColor");
    this.edgeColor = Objects.requireNonNull(edgeColor, "edgeColor");
    this.accentColor = Objects.requireNonNull(accentColor, "accentColor");
    this.selectionColor = Objects.requireNonNull(selectionColor, "selectionColor");
    this.changed = Objects.requireNonNull(changed, "changed");
    this.submitted = Objects.requireNonNull(submitted, "submitted");
    this.cancelled = Objects.requireNonNull(cancelled, "cancelled");
  }

  void bind(TooltipMakerAPI nextMeasure, LabelAPI nextLabel) {
    measure = Objects.requireNonNull(nextMeasure, "measure");
    label = Objects.requireNonNull(nextLabel, "label");
    refresh();
  }

  boolean contains(InputEventAPI event) {
    return position != null && event != null && position.containsEvent(event);
  }

  void focus() {
    if (state.focusAtEnd()) {
      refresh();
    }
  }

  void blur() {
    if (state.blur()) {
      draggingSelection = false;
      refresh();
    }
  }

  boolean focused() {
    return state.focused();
  }

  String text() {
    return state.text();
  }

  void setText(String value) {
    state.selectAll();
    state.replaceSelection(value == null ? "" : value);
    state.moveCursorEnd(false);
    refresh();
  }

  /**
   * 由父工作台直接把事件交给当前模态输入框。
   *
   * <p>嵌套 CustomPanel 是否收到输入受引擎焦点树影响；父层单点转发可避免重复输入，也不依赖 TextFieldAPI 的内部焦点。
   */
  boolean handleInputEvent(InputEventAPI event) {
    if (event == null || event.isConsumed()) {
      return false;
    }
    if (event.isLMBDownEvent()) {
      if (!contains(event)) {
        return false;
      }
      state.focusAtEnd();
      draggingSelection = true;
      lastPointerX = event.getX();
      moveCursorToPointer(lastPointerX);
      refresh();
      return true;
    }
    if (event.isMouseMoveEvent() && draggingSelection) {
      if (!Mouse.isButtonDown(0)) {
        moveCursorToPointer(lastPointerX);
        draggingSelection = false;
        refresh();
        return true;
      }
      lastPointerX = event.getX();
      moveCursorToPointer(lastPointerX);
      refresh();
      return true;
    }
    if (event.isLMBUpEvent() && draggingSelection) {
      lastPointerX = event.getX();
      moveCursorToPointer(lastPointerX);
      draggingSelection = false;
      refresh();
      return true;
    }
    if (!(event.isKeyDownEvent() || event.isRepeat()) || !state.focused()) {
      return false;
    }
    return handleKey(event);
  }

  @Override
  public void positionChanged(PositionAPI nextPosition) {
    position = nextPosition;
  }

  @Override
  public void renderBelow(float alphaMult) {
    if (position == null || position.getWidth() <= 0f || position.getHeight() <= 0f) {
      return;
    }
    float alpha = clamp01(alphaMult);
    float left = position.getX();
    float bottom = position.getY();
    float right = left + position.getWidth();
    float top = bottom + position.getHeight();
    drawFilledRect(left, bottom, position.getWidth(), position.getHeight(), panelColor, alpha);
    Color border = state.focused() ? accentColor : edgeColor;
    drawLine(left, bottom, right, bottom, border, alpha);
    drawLine(right, bottom, right, top, border, alpha);
    drawLine(right, top, left, top, border, alpha);
    drawLine(left, top, left, bottom, border, alpha);
    if (state.focused()) {
      drawLine(left + 3f, bottom + 1f, right - 3f, bottom + 1f, accentColor, alpha);
    }
    drawSelection(alpha);
  }

  @Override
  public void render(float alphaMult) {
    if (!state.focused()
        || position == null
        || label == null
        || Math.floorDiv(System.nanoTime(), CARET_BLINK_NANOS) % 2L != 0L) {
      return;
    }
    float x = position.getX() + HORIZONTAL_PADDING + cursorWidth();
    float bottom = position.getY() + 6f;
    float top = position.getY() + position.getHeight() - 6f;
    drawLine(x, bottom, x, top, accentColor, clamp01(alphaMult));
  }

  private boolean handleKey(InputEventAPI event) {
    int key = event.getEventValue();
    boolean control = controlDown(event);
    boolean shift = shiftDown(event);
    if (key == Keyboard.KEY_RETURN || key == Keyboard.KEY_NUMPADENTER) {
      submitted.run();
      return true;
    }
    if (key == Keyboard.KEY_ESCAPE) {
      cancelled.run();
      return true;
    }
    if (control && key == Keyboard.KEY_A) {
      state.selectAll();
      refresh();
      return true;
    }
    if (control && key == Keyboard.KEY_C) {
      copySelection();
      return true;
    }
    if (control && key == Keyboard.KEY_X) {
      if (copySelection()) {
        state.replaceSelection("");
        refresh();
        changed.run();
      }
      return true;
    }
    if (control && key == Keyboard.KEY_V) {
      pasteClipboard();
      return true;
    }
    if (key == Keyboard.KEY_BACK) {
      if (state.backspace()) {
        refresh();
        changed.run();
      }
      return true;
    }
    if (key == Keyboard.KEY_DELETE) {
      if (state.delete()) {
        refresh();
        changed.run();
      }
      return true;
    }
    if (key == Keyboard.KEY_LEFT) {
      state.moveCursor(-1, shift);
      refresh();
      return true;
    }
    if (key == Keyboard.KEY_RIGHT) {
      state.moveCursor(1, shift);
      refresh();
      return true;
    }
    if (key == Keyboard.KEY_HOME || key == Keyboard.KEY_UP) {
      state.moveCursorHome(shift);
      refresh();
      return true;
    }
    if (key == Keyboard.KEY_END || key == Keyboard.KEY_DOWN) {
      state.moveCursorEnd(shift);
      refresh();
      return true;
    }
    if (control || event.isAltDown() || event.isModifierKey()) {
      return true;
    }
    char typed = event.getEventChar();
    if (typed == '\0') {
      return false;
    }
    if (state.insertText(Character.toString(typed))) {
      refresh();
      changed.run();
    }
    return true;
  }

  private void pasteClipboard() {
    String value = clipboardText();
    if (value.isEmpty()) {
      return;
    }
    if (state.insertText(value)) {
      refresh();
      changed.run();
    }
  }

  private boolean copySelection() {
    String selected = state.selectedText();
    if (selected.isEmpty()) {
      return false;
    }
    try {
      Toolkit.getDefaultToolkit()
          .getSystemClipboard()
          .setContents(new StringSelection(selected), null);
      return true;
    } catch (RuntimeException | LinkageError failure) {
      return false;
    }
  }

  private static String clipboardText() {
    try {
      Object value =
          Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
      return value instanceof String ? (String) value : "";
    } catch (Exception | LinkageError failure) {
      return "";
    }
  }

  private void moveCursorToPointer(float pointerX) {
    if (measure == null || position == null) {
      return;
    }
    float left = position.getX() + HORIZONTAL_PADDING;
    float right = position.getX() + position.getWidth() - HORIZONTAL_PADDING;
    float boundedX = Math.max(left, Math.min(right, pointerX));
    float local = Math.max(0f, boundedX - left);
    String text = state.text();
    int bestIndex = 0;
    float bestDistance = local;
    for (int index = 1; index <= text.codePointCount(0, text.length()); index++) {
      int end = text.offsetByCodePoints(0, index);
      float width = measure.computeStringWidth(text.substring(0, end));
      float distance = Math.abs(local - width);
      if (distance < bestDistance) {
        bestDistance = distance;
        bestIndex = index;
      }
    }
    state.setCursor(bestIndex, false);
  }

  private void refresh() {
    if (label == null) {
      return;
    }
    String value = state.text();
    label.setText(value.isEmpty() ? emptyDisplay.get() : value);
    label.setColor(state.focused() && !value.isEmpty() ? textColor : mutedColor);
  }

  private void drawSelection(float alphaMult) {
    if (!state.hasSelection() || measure == null || label == null) {
      return;
    }
    String text = state.text();
    int startOffset = text.offsetByCodePoints(0, state.selectionStart());
    int endOffset = text.offsetByCodePoints(0, state.selectionEnd());
    float leftWidth = measure.computeStringWidth(text.substring(0, startOffset));
    float rightWidth = measure.computeStringWidth(text.substring(0, endOffset));
    drawFilledRect(
        position.getX() + HORIZONTAL_PADDING + leftWidth,
        position.getY() + 5f,
        Math.max(1f, rightWidth - leftWidth),
        Math.max(1f, position.getHeight() - 10f),
        selectionColor,
        clamp01(alphaMult) * 0.62f);
  }

  private float cursorWidth() {
    if (measure == null || state.cursorCodePointIndex() <= 0) {
      return 0f;
    }
    String text = state.text();
    int offset = text.offsetByCodePoints(0, state.cursorCodePointIndex());
    return measure.computeStringWidth(text.substring(0, offset));
  }

  private static boolean controlDown(InputEventAPI event) {
    return event.isCtrlDown()
        || Keyboard.isKeyDown(Keyboard.KEY_LCONTROL)
        || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
  }

  private static boolean shiftDown(InputEventAPI event) {
    return event.isShiftDown()
        || Keyboard.isKeyDown(Keyboard.KEY_LSHIFT)
        || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT);
  }

  private static void drawFilledRect(
      float x, float y, float width, float height, Color color, float alpha) {
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    try {
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      setColor(color, alpha);
      GL11.glRectf(x, y, x + width, y + height);
    } finally {
      GL11.glPopAttrib();
    }
  }

  private static void drawLine(float x1, float y1, float x2, float y2, Color color, float alpha) {
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    try {
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glLineWidth(1f);
      setColor(color, alpha);
      GL11.glBegin(GL11.GL_LINES);
      GL11.glVertex2f(x1, y1);
      GL11.glVertex2f(x2, y2);
      GL11.glEnd();
    } finally {
      GL11.glPopAttrib();
    }
  }

  private static void setColor(Color color, float alpha) {
    GL11.glColor4f(
        color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f, clamp01(alpha));
  }

  private static float clamp01(float value) {
    return Math.max(0f, Math.min(1f, value));
  }
}
