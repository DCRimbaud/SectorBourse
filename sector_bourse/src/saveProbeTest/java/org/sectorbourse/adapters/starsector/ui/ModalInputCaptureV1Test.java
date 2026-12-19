/*
 * 职责：验证 Modal residual input gate 只消费尚未被内部控件认领的事件。
 * 输入输出：代理 InputEventAPI 的 consumed 状态和 consume 次数产生确定结果。
 * 边界：不加载游戏窗口，不验证真实 Campaign 输入监听器或 GL 事件顺序。
 * 失败语义：null、已消费事件重复 consume 或 residual 事件漏消费都会使测试失败。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.input.InputEventAPI;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ModalInputCaptureV1Test {
  @Test
  void consumesEveryResidualInputKind() {
    for (String kind : new String[] {"key", "mouse", "wheel"}) {
      TestEvent event = new TestEvent(false, kind);
      assertTrue(ModalInputCaptureV1.captureResidual(event.api()), kind);
      assertTrue(event.consumed(), kind);
      assertTrue(event.consumeCalls() == 1, kind);
    }
  }

  @Test
  void leavesNullAndAlreadyConsumedEventsUntouched() {
    assertFalse(ModalInputCaptureV1.captureResidual((InputEventAPI) null));

    TestEvent event = new TestEvent(true, "consumed");
    assertFalse(ModalInputCaptureV1.captureResidual(event.api()));
    assertTrue(event.consumed());
    assertTrue(event.consumeCalls() == 0);
  }

  @Test
  void capturesEveryRemainingEventAfterModalHandlesAnEarlierEvent() {
    TestEvent residualKey = new TestEvent(false, "residual-key");
    TestEvent alreadyConsumed = new TestEvent(true, "already-consumed");
    TestEvent residualWheel = new TestEvent(false, "residual-wheel");

    assertTrue(
        ModalInputCaptureV1.captureResidual(
                Arrays.asList(null, residualKey.api(), alreadyConsumed.api(), residualWheel.api()))
            == 2);
    assertTrue(residualKey.consumed());
    assertTrue(residualWheel.consumed());
    assertTrue(alreadyConsumed.consumeCalls() == 0);
    assertTrue(ModalInputCaptureV1.captureResidual(Collections.<InputEventAPI>emptyList()) == 0);
    assertTrue(ModalInputCaptureV1.captureResidual((List<InputEventAPI>) null) == 0);
  }

  private static final class TestEvent {
    private final AtomicBoolean consumed;
    private final AtomicInteger consumeCalls = new AtomicInteger();
    private final String kind;

    private TestEvent(boolean initiallyConsumed, String kind) {
      this.consumed = new AtomicBoolean(initiallyConsumed);
      this.kind = kind;
    }

    private boolean consumed() {
      return consumed.get();
    }

    private int consumeCalls() {
      return consumeCalls.get();
    }

    private InputEventAPI api() {
      return (InputEventAPI)
          Proxy.newProxyInstance(
              InputEventAPI.class.getClassLoader(),
              new Class<?>[] {InputEventAPI.class},
              (proxy, method, arguments) ->
                  switch (method.getName()) {
                    case "isConsumed" -> consumed.get();
                    case "consume" -> {
                      consumeCalls.incrementAndGet();
                      consumed.set(true);
                      yield null;
                    }
                    case "toString" -> "modal-test-event-" + kind;
                    case "hashCode" -> Integer.valueOf(System.identityHashCode(proxy));
                    case "equals" -> Boolean.valueOf(proxy == arguments[0]);
                    default -> null;
                  });
    }
  }
}
