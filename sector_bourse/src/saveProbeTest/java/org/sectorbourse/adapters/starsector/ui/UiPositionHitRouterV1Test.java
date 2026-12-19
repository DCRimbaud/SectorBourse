/*
 * 职责：验证固定控件 PositionAPI 路由的层隔离、同层倒序、disabled 阻断和 owner 清理。
 * 边界：使用最小代理事件和位置，不启动游戏，也不覆盖 Tooltip/GL 的真实绘制顺序。
 * 失败语义：任何坐标翻转、跨层穿透或 consumed 事件读取都会使测试失败。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class UiPositionHitRouterV1Test {
  @Test
  void topmostTargetInActiveLayerConsumesAndDispatches() {
    UiPositionHitRouterV1 router = new UiPositionHitRouterV1();
    router.register(
        UiPositionHitRouterV1.LayerV1.BASE, "first", position(true), "first-action", true);
    router.register(
        UiPositionHitRouterV1.LayerV1.BASE, "second", position(true), "second-action", true);
    TestEvent event = new TestEvent(false);
    AtomicReference<Object> selected = new AtomicReference<Object>();

    assertTrue(
        router.dispatchPointerDown(
            UiPositionHitRouterV1.LayerV1.BASE, event.inputEvent(), selected::set));
    assertTrue(event.consumed());
    assertEquals("second-action", selected.get());
  }

  @Test
  void activeLayerDoesNotScanLowerLayerTargets() {
    UiPositionHitRouterV1 router = new UiPositionHitRouterV1();
    router.register(
        UiPositionHitRouterV1.LayerV1.BASE, "base", position(true), "base-action", true);
    router.register(
        UiPositionHitRouterV1.LayerV1.MODAL, "modal", position(false), "modal-action", true);
    TestEvent event = new TestEvent(false);
    List<Object> selected = new ArrayList<Object>();

    assertFalse(
        router.dispatchPointerDown(
            UiPositionHitRouterV1.LayerV1.MODAL, event.inputEvent(), selected::add));
    assertFalse(event.consumed());
    assertTrue(selected.isEmpty());
  }

  @Test
  void disabledTargetConsumesWithoutDispatching() {
    UiPositionHitRouterV1 router = new UiPositionHitRouterV1();
    router.register(
        UiPositionHitRouterV1.LayerV1.POPOVER,
        "disabled",
        position(true),
        "disabled-action",
        false);
    TestEvent event = new TestEvent(false);
    List<Object> selected = new ArrayList<Object>();

    assertTrue(
        router.dispatchPointerDown(
            UiPositionHitRouterV1.LayerV1.POPOVER, event.inputEvent(), selected::add));
    assertTrue(event.consumed());
    assertTrue(selected.isEmpty());
  }

  @Test
  void ownerClearLeavesOtherTargetsInTheSameLayer() {
    UiPositionHitRouterV1 router = new UiPositionHitRouterV1();
    router.register(
        UiPositionHitRouterV1.LayerV1.BASE, "removed", position(true), "removed-action", true);
    router.register(
        UiPositionHitRouterV1.LayerV1.BASE, "kept", position(true), "kept-action", true);
    router.clearOwner(UiPositionHitRouterV1.LayerV1.BASE, "removed");
    TestEvent event = new TestEvent(false);
    AtomicReference<Object> selected = new AtomicReference<Object>();

    assertTrue(
        router.dispatchPointerDown(
            UiPositionHitRouterV1.LayerV1.BASE, event.inputEvent(), selected::set));
    assertEquals("kept-action", selected.get());
    assertEquals(1, router.size(UiPositionHitRouterV1.LayerV1.BASE));
  }

  @Test
  void consumedEventIsIgnoredBeforeReadingPosition() {
    UiPositionHitRouterV1 router = new UiPositionHitRouterV1();
    router.register(
        UiPositionHitRouterV1.LayerV1.BASE, "must-not-read", refusingPosition(), "action", true);
    TestEvent event = new TestEvent(true);

    assertFalse(
        router.dispatchPointerDown(
            UiPositionHitRouterV1.LayerV1.BASE,
            event.inputEvent(),
            ignored -> {
              throw new AssertionError("consumed event dispatched an action");
            }));
  }

  private static PositionAPI position(boolean contains) {
    return (PositionAPI)
        Proxy.newProxyInstance(
            PositionAPI.class.getClassLoader(),
            new Class<?>[] {PositionAPI.class},
            (proxy, method, arguments) ->
                switch (method.getName()) {
                  case "containsEvent" -> contains;
                  case "getX", "getY", "getWidth", "getHeight", "getCenterX", "getCenterY" -> 0f;
                  case "toString" -> "test-position";
                  case "hashCode" -> System.identityHashCode(proxy);
                  case "equals" -> proxy == arguments[0];
                  default -> null;
                });
  }

  private static PositionAPI refusingPosition() {
    return (PositionAPI)
        Proxy.newProxyInstance(
            PositionAPI.class.getClassLoader(),
            new Class<?>[] {PositionAPI.class},
            (proxy, method, arguments) -> {
              if ("containsEvent".equals(method.getName())) {
                throw new AssertionError("consumed event read PositionAPI.containsEvent");
              }
              if ("toString".equals(method.getName())) {
                return "refusing-position";
              }
              if ("hashCode".equals(method.getName())) {
                return System.identityHashCode(proxy);
              }
              if ("equals".equals(method.getName())) {
                return proxy == arguments[0];
              }
              return null;
            });
  }

  private static final class TestEvent {
    private boolean consumed;

    private TestEvent(boolean initiallyConsumed) {
      consumed = initiallyConsumed;
    }

    private boolean consumed() {
      return consumed;
    }

    private InputEventAPI inputEvent() {
      return (InputEventAPI)
          Proxy.newProxyInstance(
              InputEventAPI.class.getClassLoader(),
              new Class<?>[] {InputEventAPI.class},
              (proxy, method, arguments) ->
                  switch (method.getName()) {
                    case "isConsumed" -> consumed;
                    case "consume" -> {
                      consumed = true;
                      yield null;
                    }
                    case "isLMBDownEvent" -> !consumed;
                    default -> null;
                  });
    }
  }
}
