/*
 * 职责：验证单帧输入批按顺序完整送达 retained UiRoot，不因首条事件已处理而丢弃后续抬起。
 * 边界：使用最小代理事件/位置，不启动游戏或 OpenGL；覆盖局部坐标翻转和捕获生命周期。
 * 失败语义：批内按下后同批抬起不能激活、或移动提前破坏捕获，都会使测试失败。
 * 最近修改：2026-12-18。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.ui.framework.Button;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiStyle;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextStyle;

class StarsectorUiInputDispatchV1Test {
  @Test
  void singleBatchDeliversMoveDownAndUpToTheSameButton() {
    AtomicInteger activations = new AtomicInteger();
    UiRoot root = rootWithButton(activations);
    PositionAPI host = host();
    TestEvent move = new TestEvent(EventKind.MOVE, 120, 215);
    TestEvent down = new TestEvent(EventKind.DOWN, 120, 215);
    TestEvent up = new TestEvent(EventKind.UP, 122, 215);

    StarsectorUiInputDispatchV1.dispatchAll(
        root, host, Arrays.<InputEventAPI>asList(move.api(), down.api(), up.api()));

    assertEquals(1, activations.get());
    assertTrue(down.consumed());
    assertTrue(up.consumed());
    assertFalse(root.hasPointerCapture());
  }

  @Test
  void moveBeforeReleaseDoesNotErasePendingClickOrSkipTheUpEvent() {
    AtomicInteger activations = new AtomicInteger();
    UiRoot root = rootWithButton(activations);
    PositionAPI host = host();
    TestEvent down = new TestEvent(EventKind.DOWN, 120, 215);
    StarsectorUiInputDispatchV1.dispatchAll(
        root, host, Collections.<InputEventAPI>singletonList(down.api()));
    assertTrue(root.hasPointerCapture());

    TestEvent move = new TestEvent(EventKind.MOVE, 121, 215);
    TestEvent up = new TestEvent(EventKind.UP, 121, 215);
    StarsectorUiInputDispatchV1.dispatchAll(
        root, host, Arrays.<InputEventAPI>asList(move.api(), up.api()));

    assertEquals(1, activations.get());
    assertTrue(up.consumed());
    assertFalse(root.hasPointerCapture());
  }

  @Test
  void consumedEventIsSkippedBeforeCoordinatesAreRead() {
    AtomicInteger activations = new AtomicInteger();
    UiRoot root = rootWithButton(activations);
    TestEvent consumed = new TestEvent(EventKind.DOWN, 120, 215);
    consumed.consume();
    consumed.failOnCoordinateRead();

    StarsectorUiInputDispatchV1.dispatchAll(
        root, host(), Collections.<InputEventAPI>singletonList(consumed.api()));

    assertEquals(0, activations.get());
    assertFalse(root.hasPointerCapture());
  }

  private static UiRoot rootWithButton(AtomicInteger activations) {
    Button button =
        new Button(
            UiStyle.fixed(80, 30),
            "BUY",
            UiTextStyle.singleLine("test", 12),
            0xffffffff,
            ignored -> {
              activations.incrementAndGet();
              return true;
            });
    UiRoot root = new UiRoot(button);
    root.layout(UiRect.viewport(80f, 30f));
    return root;
  }

  private static PositionAPI host() {
    return (PositionAPI)
        Proxy.newProxyInstance(
            PositionAPI.class.getClassLoader(),
            new Class<?>[] {PositionAPI.class},
            (proxy, method, arguments) ->
                switch (method.getName()) {
                  case "getX" -> 100f;
                  case "getY" -> 200f;
                  case "getWidth" -> 80f;
                  case "getHeight" -> 30f;
                  case "getCenterX" -> 140f;
                  case "getCenterY" -> 215f;
                  case "toString" -> "test-position";
                  case "hashCode" -> System.identityHashCode(proxy);
                  case "equals" -> proxy == arguments[0];
                  default -> null;
                });
  }

  private enum EventKind {
    MOVE,
    DOWN,
    UP
  }

  private static final class TestEvent {
    private final EventKind kind;
    private final int x;
    private final int y;
    private boolean consumed;
    private boolean failOnCoordinateRead;

    private TestEvent(EventKind kind, int x, int y) {
      this.kind = kind;
      this.x = x;
      this.y = y;
    }

    private void consume() {
      consumed = true;
    }

    private boolean consumed() {
      return consumed;
    }

    private void failOnCoordinateRead() {
      failOnCoordinateRead = true;
    }

    private InputEventAPI api() {
      return (InputEventAPI)
          Proxy.newProxyInstance(
              InputEventAPI.class.getClassLoader(),
              new Class<?>[] {InputEventAPI.class},
              (proxy, method, arguments) -> {
                switch (method.getName()) {
                  case "isConsumed":
                    return consumed;
                  case "consume":
                    consumed = true;
                    return null;
                  case "isMouseEvent":
                    return true;
                  case "isKeyboardEvent":
                  case "isKeyUpEvent":
                  case "isKeyDownEvent":
                  case "isRepeat":
                  case "isMouseScrollEvent":
                  case "isShiftDown":
                  case "isDoubleClick":
                  case "isModifierKey":
                    return false;
                  case "isCtrlDown":
                  case "isAltDown":
                    // 短路 Keyboard.isKeyDown，避免无显示环境测试触碰 LWJGL 原生状态。
                    return true;
                  case "isLMBDownEvent":
                    return kind == EventKind.DOWN;
                  case "isLMBUpEvent":
                    return kind == EventKind.UP;
                  case "isMouseMoveEvent":
                    return kind == EventKind.MOVE;
                  case "getX":
                    if (failOnCoordinateRead) {
                      throw new AssertionError("consumed event coordinates were read");
                    }
                    return x;
                  case "getY":
                    if (failOnCoordinateRead) {
                      throw new AssertionError("consumed event coordinates were read");
                    }
                    return y;
                  case "getEventValue":
                    return 0;
                  case "getEventChar":
                    return '\0';
                  case "toString":
                    return kind + "@" + x + "," + y;
                  case "hashCode":
                    return System.identityHashCode(proxy);
                  case "equals":
                    return proxy == arguments[0];
                  default:
                    return null;
                }
              });
    }
  }
}
