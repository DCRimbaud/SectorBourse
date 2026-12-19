/*
 * 职责：向 retained UI 层提供与具体游戏后端解耦的键鼠和滚轮输入事件。
 * 边界：只携带标准化字段，不读取当前鼠标、键盘或业务状态；adapter 负责映射宿主键码与输入字符。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 不可变的 UI 输入事件。 */
public final class UiInputEventV1 {
  public static final int KEY_ESCAPE = 27;
  public static final int KEY_ENTER = 13;
  public static final int KEY_SPACE = 32;
  public static final int KEY_TAB = 9;
  public static final int KEY_BACKSPACE = 8;
  public static final int KEY_DELETE = 127;
  public static final int KEY_HOME = 36;
  public static final int KEY_END = 35;
  public static final int KEY_LEFT = 37;
  public static final int KEY_UP = 38;
  public static final int KEY_RIGHT = 39;
  public static final int KEY_DOWN = 40;
  public static final int KEY_A = 65;
  public static final int KEY_C = 67;
  public static final int KEY_V = 86;
  public static final int KEY_X = 88;
  public static final int MODIFIER_SHIFT = 1;
  public static final int MODIFIER_CONTROL = 2;
  public static final int MODIFIER_ALT = 4;

  /** 输入事件类别。 */
  public enum Kind {
    KEY_DOWN,
    KEY_UP,
    POINTER_DOWN,
    POINTER_MOVE,
    POINTER_UP,
    WHEEL
  }

  private final Kind kind;
  private final int keyCode;
  private final float x;
  private final float y;
  private final float wheelDelta;
  private final int modifiers;
  private final int typedCodePoint;
  private final boolean primaryButtonDown;

  private UiInputEventV1(
      Kind kind,
      int keyCode,
      float x,
      float y,
      float wheelDelta,
      int modifiers,
      int typedCodePoint,
      boolean primaryButtonDown) {
    this.kind = Objects.requireNonNull(kind, "kind");
    this.keyCode = keyCode;
    this.x = x;
    this.y = y;
    this.wheelDelta = wheelDelta;
    this.modifiers = modifiers;
    this.typedCodePoint = typedCodePoint;
    this.primaryButtonDown = primaryButtonDown;
  }

  public static UiInputEventV1 keyDown(int keyCode, int modifiers) {
    return keyDown(keyCode, modifiers, 0);
  }

  /** 创建同时携带已映射输入字符的按键事件；0 表示没有可输入字符。 */
  public static UiInputEventV1 keyDown(int keyCode, int modifiers, int typedCodePoint) {
    if (typedCodePoint != 0 && !Character.isValidCodePoint(typedCodePoint)) {
      throw new IllegalArgumentException(
          "typedCodePoint must be zero or a valid Unicode code point");
    }
    return new UiInputEventV1(Kind.KEY_DOWN, keyCode, 0f, 0f, 0f, modifiers, typedCodePoint, false);
  }

  public static UiInputEventV1 keyUp(int keyCode, int modifiers) {
    return new UiInputEventV1(Kind.KEY_UP, keyCode, 0f, 0f, 0f, modifiers, 0, false);
  }

  public static UiInputEventV1 pointerDown(float x, float y, int modifiers) {
    return new UiInputEventV1(
        Kind.POINTER_DOWN, 0, finite(x, "x"), finite(y, "y"), 0f, modifiers, 0, true);
  }

  public static UiInputEventV1 pointerMove(float x, float y, int modifiers) {
    return pointerMove(x, y, modifiers, true);
  }

  /** 创建携带主键按下状态的移动事件；释放事件丢失时节点可据此结束拖选。 */
  public static UiInputEventV1 pointerMove(
      float x, float y, int modifiers, boolean primaryButtonDown) {
    return new UiInputEventV1(
        Kind.POINTER_MOVE, 0, finite(x, "x"), finite(y, "y"), 0f, modifiers, 0, primaryButtonDown);
  }

  public static UiInputEventV1 pointerUp(float x, float y, int modifiers) {
    return new UiInputEventV1(
        Kind.POINTER_UP, 0, finite(x, "x"), finite(y, "y"), 0f, modifiers, 0, false);
  }

  public static UiInputEventV1 wheel(float x, float y, float delta) {
    return wheel(x, y, delta, 0);
  }

  /** 创建携带 Ctrl/Shift 状态的滚轮事件，供图表的双轴锚点缩放使用。 */
  public static UiInputEventV1 wheel(float x, float y, float delta, int modifiers) {
    return new UiInputEventV1(
        Kind.WHEEL, 0, finite(x, "x"), finite(y, "y"), finite(delta, "delta"), modifiers, 0, false);
  }

  public Kind kind() {
    return kind;
  }

  public int keyCode() {
    return keyCode;
  }

  public float x() {
    return x;
  }

  public float y() {
    return y;
  }

  public float wheelDelta() {
    return wheelDelta;
  }

  public int modifiers() {
    return modifiers;
  }

  /** 返回本次按键可输入的 Unicode code point；0 表示没有可输入字符。 */
  public int typedCodePoint() {
    return typedCodePoint;
  }

  /** 指针事件发生时主键是否处于按下状态；移动事件据此结束丢失释放的拖选。 */
  public boolean primaryButtonDown() {
    return primaryButtonDown;
  }

  public boolean hasModifier(int modifier) {
    return (modifiers & modifier) != 0;
  }

  public boolean isKey() {
    return kind == Kind.KEY_DOWN || kind == Kind.KEY_UP;
  }

  public boolean isPointer() {
    return kind == Kind.POINTER_DOWN
        || kind == Kind.POINTER_MOVE
        || kind == Kind.POINTER_UP
        || kind == Kind.WHEEL;
  }

  private static float finite(float value, String field) {
    if (!Float.isFinite(value)) {
      throw new IllegalArgumentException(field + " must be finite");
    }
    return value;
  }
}
