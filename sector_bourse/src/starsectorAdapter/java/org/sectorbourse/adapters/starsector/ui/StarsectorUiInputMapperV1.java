/*
 * 职责：把 Starsector 键鼠输入和 PositionAPI 坐标映射为框架无关的 UiInputEventV1。
 * 输入/输出：InputEventAPI 与宿主 PositionAPI 输出标准化事件；未知按键保留原键码。
 * 不变量：指针坐标统一为宿主左上方原点；Enter/Escape/Tab/方向键与编辑快捷键只映射一次。
 * 边界：不读取业务状态、不命中控件、不消费原事件；输入所有权由 UiRoot 与宿主插件决定。
 * 失败语义：空事件返回 null；未映射字符不伪造输入文本。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import java.util.Objects;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.sectorbourse.adapters.starsector.ui.framework.UiInputEventV1;

/** 游戏输入到共享 retained 输入事件的单一映射入口。 */
final class StarsectorUiInputMapperV1 {
  private StarsectorUiInputMapperV1() {}

  static UiInputEventV1 pointerDown(InputEventAPI event, PositionAPI host) {
    return pointerDown(event, host, 1f);
  }

  static UiInputEventV1 pointerDown(InputEventAPI event, PositionAPI host, float contentScale) {
    if (event == null || host == null) {
      return null;
    }
    return UiInputEventV1.pointerDown(
        localX(event, host, contentScale), localY(event, host, contentScale), modifiers(event));
  }

  static UiInputEventV1 pointerMove(InputEventAPI event, PositionAPI host) {
    return pointerMove(event, host, 1f);
  }

  static UiInputEventV1 pointerMove(InputEventAPI event, PositionAPI host, float contentScale) {
    if (event == null || host == null) {
      return null;
    }
    return UiInputEventV1.pointerMove(
        localX(event, host, contentScale),
        localY(event, host, contentScale),
        modifiers(event),
        primaryButtonDown());
  }

  static UiInputEventV1 pointerUp(InputEventAPI event, PositionAPI host) {
    return pointerUp(event, host, 1f);
  }

  static UiInputEventV1 pointerUp(InputEventAPI event, PositionAPI host, float contentScale) {
    if (event == null || host == null) {
      return null;
    }
    return UiInputEventV1.pointerUp(
        localX(event, host, contentScale), localY(event, host, contentScale), modifiers(event));
  }

  static UiInputEventV1 wheel(InputEventAPI event, PositionAPI host) {
    return wheel(event, host, 1f);
  }

  static UiInputEventV1 wheel(InputEventAPI event, PositionAPI host, float contentScale) {
    if (event == null || host == null) {
      return null;
    }
    return UiInputEventV1.wheel(
        localX(event, host, contentScale),
        localY(event, host, contentScale),
        event.getEventValue(),
        modifiers(event));
  }

  static UiInputEventV1 key(InputEventAPI event) {
    Objects.requireNonNull(event, "event");
    int keyCode = mapKeyCode(event.getEventValue());
    int modifiers = modifiers(event);
    if (event.isKeyUpEvent()) {
      return UiInputEventV1.keyUp(keyCode, modifiers);
    }
    if (!event.isKeyDownEvent() && !event.isRepeat()) {
      return null;
    }
    int typed = typedCodePoint(event, modifiers);
    return UiInputEventV1.keyDown(keyCode, modifiers, typed);
  }

  static int modifiers(InputEventAPI event) {
    int result = 0;
    if (event.isShiftDown()) {
      result |= UiInputEventV1.MODIFIER_SHIFT;
    }
    if (event.isCtrlDown()
        || Keyboard.isKeyDown(Keyboard.KEY_LCONTROL)
        || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL)) {
      result |= UiInputEventV1.MODIFIER_CONTROL;
    }
    if (event.isAltDown()
        || Keyboard.isKeyDown(Keyboard.KEY_LMENU)
        || Keyboard.isKeyDown(Keyboard.KEY_RMENU)) {
      result |= UiInputEventV1.MODIFIER_ALT;
    }
    return result;
  }

  private static int mapKeyCode(int rawKeyCode) {
    if (rawKeyCode == Keyboard.KEY_ESCAPE) {
      return UiInputEventV1.KEY_ESCAPE;
    }
    if (rawKeyCode == Keyboard.KEY_RETURN || rawKeyCode == Keyboard.KEY_NUMPADENTER) {
      return UiInputEventV1.KEY_ENTER;
    }
    if (rawKeyCode == Keyboard.KEY_SPACE) {
      return UiInputEventV1.KEY_SPACE;
    }
    if (rawKeyCode == Keyboard.KEY_TAB) {
      return UiInputEventV1.KEY_TAB;
    }
    if (rawKeyCode == Keyboard.KEY_BACK) {
      return UiInputEventV1.KEY_BACKSPACE;
    }
    if (rawKeyCode == Keyboard.KEY_DELETE) {
      return UiInputEventV1.KEY_DELETE;
    }
    if (rawKeyCode == Keyboard.KEY_LEFT) {
      return UiInputEventV1.KEY_LEFT;
    }
    if (rawKeyCode == Keyboard.KEY_RIGHT) {
      return UiInputEventV1.KEY_RIGHT;
    }
    if (rawKeyCode == Keyboard.KEY_UP) {
      return UiInputEventV1.KEY_UP;
    }
    if (rawKeyCode == Keyboard.KEY_DOWN) {
      return UiInputEventV1.KEY_DOWN;
    }
    if (rawKeyCode == Keyboard.KEY_HOME) {
      return UiInputEventV1.KEY_HOME;
    }
    if (rawKeyCode == Keyboard.KEY_END) {
      return UiInputEventV1.KEY_END;
    }
    if (rawKeyCode == Keyboard.KEY_A) {
      return UiInputEventV1.KEY_A;
    }
    if (rawKeyCode == Keyboard.KEY_C) {
      return UiInputEventV1.KEY_C;
    }
    if (rawKeyCode == Keyboard.KEY_V) {
      return UiInputEventV1.KEY_V;
    }
    if (rawKeyCode == Keyboard.KEY_X) {
      return UiInputEventV1.KEY_X;
    }
    return rawKeyCode;
  }

  private static int typedCodePoint(InputEventAPI event, int modifiers) {
    if ((modifiers & (UiInputEventV1.MODIFIER_CONTROL | UiInputEventV1.MODIFIER_ALT)) != 0) {
      return 0;
    }
    char typed = event.getEventChar();
    if (typed != '\0' && !Character.isISOControl(typed)) {
      return typed;
    }
    // 部分嵌套面板拿不到引擎文本焦点时 getEventChar() 为 0；数字/字母按 LWJGL 键码兜底。
    return keyCodeToCharacter(event.getEventValue(), modifiers);
  }

  private static int keyCodeToCharacter(int rawKeyCode, int modifiers) {
    boolean shift = (modifiers & UiInputEventV1.MODIFIER_SHIFT) != 0;
    switch (rawKeyCode) {
      case Keyboard.KEY_0:
        return shift ? ')' : '0';
      case Keyboard.KEY_1:
        return shift ? '!' : '1';
      case Keyboard.KEY_2:
        return shift ? '@' : '2';
      case Keyboard.KEY_3:
        return shift ? '#' : '3';
      case Keyboard.KEY_4:
        return shift ? '$' : '4';
      case Keyboard.KEY_5:
        return shift ? '%' : '5';
      case Keyboard.KEY_6:
        return shift ? '^' : '6';
      case Keyboard.KEY_7:
        return shift ? '&' : '7';
      case Keyboard.KEY_8:
        return shift ? '*' : '8';
      case Keyboard.KEY_9:
        return shift ? '(' : '9';
      case Keyboard.KEY_NUMPAD0:
        return '0';
      case Keyboard.KEY_NUMPAD1:
        return '1';
      case Keyboard.KEY_NUMPAD2:
        return '2';
      case Keyboard.KEY_NUMPAD3:
        return '3';
      case Keyboard.KEY_NUMPAD4:
        return '4';
      case Keyboard.KEY_NUMPAD5:
        return '5';
      case Keyboard.KEY_NUMPAD6:
        return '6';
      case Keyboard.KEY_NUMPAD7:
        return '7';
      case Keyboard.KEY_NUMPAD8:
        return '8';
      case Keyboard.KEY_NUMPAD9:
        return '9';
      case Keyboard.KEY_DECIMAL:
      case Keyboard.KEY_PERIOD:
        return '.';
      case Keyboard.KEY_NUMPADCOMMA:
      case Keyboard.KEY_COMMA:
        return ',';
      case Keyboard.KEY_MINUS:
        return shift ? '_' : '-';
      case Keyboard.KEY_EQUALS:
        return shift ? '+' : '=';
      case Keyboard.KEY_SPACE:
        return ' ';
      default:
        break;
    }
    String name = Keyboard.getKeyName(rawKeyCode);
    if (name == null || name.length() != 1) {
      return 0;
    }
    char letter = name.charAt(0);
    if (letter >= 'A' && letter <= 'Z') {
      return shift ? letter : Character.toLowerCase(letter);
    }
    return letter >= '0' && letter <= '9' ? letter : 0;
  }

  private static boolean primaryButtonDown() {
    try {
      return Mouse.isButtonDown(0);
    } catch (RuntimeException | LinkageError ignored) {
      return true;
    }
  }

  private static float localX(InputEventAPI event, PositionAPI host, float contentScale) {
    return (event.getX() - host.getX()) / safeScale(contentScale);
  }

  private static float localY(InputEventAPI event, PositionAPI host, float contentScale) {
    return (host.getY() + host.getHeight() - event.getY()) / safeScale(contentScale);
  }

  private static float safeScale(float contentScale) {
    return Float.isFinite(contentScale) && contentScale > 0f ? contentScale : 1f;
  }
}
