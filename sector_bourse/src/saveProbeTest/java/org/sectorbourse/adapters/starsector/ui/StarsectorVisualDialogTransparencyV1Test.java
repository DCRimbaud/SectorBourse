/*
 * 测试职责：验证透明壳层只调用公开 API，不依赖反射或游戏私有字段。
 * 边界：使用接口代理替身，不加载游戏窗口、不访问私有类、不启动游戏。
 * 最近修改：2026-12-10。
 */

package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.ui.CustomPanelAPI;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** 验证透明适配只依赖公开接口，不要求脚本沙箱开放反射能力。 */
class StarsectorVisualDialogTransparencyV1Test {
  /** 父对话框 dim 必须通过 InteractionDialogAPI 直接归零。 */
  @Test
  void clearsInteractionDialogDimThroughPublicApi() {
    AtomicReference<Float> dim = new AtomicReference<Float>(Float.valueOf(0.75f));
    InteractionDialogAPI dialog =
        (InteractionDialogAPI)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {InteractionDialogAPI.class},
                (proxy, method, arguments) -> {
                  if ("setBackgroundDimAmount".equals(method.getName())) {
                    dim.set((Float) arguments[0]);
                    return null;
                  }
                  return defaultValue(method, proxy, arguments);
                });

    assertTrue(StarsectorVisualDialogTransparencyV1.configureInteractionDialog(dialog));
    assertEquals(0f, dim.get().floatValue());
  }

  /** 自定义面板保持正常不透明度，由终端主题单独控制各数据区背景。 */
  @Test
  void preservesCustomPanelOpacityThroughPublicApi() {
    AtomicReference<Float> opacity = new AtomicReference<Float>(Float.valueOf(0.25f));
    CustomPanelAPI root =
        (CustomPanelAPI)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {CustomPanelAPI.class},
                (proxy, method, arguments) -> {
                  if ("setOpacity".equals(method.getName())) {
                    opacity.set((Float) arguments[0]);
                    return null;
                  }
                  return defaultValue(method, proxy, arguments);
                });

    assertTrue(StarsectorVisualDialogTransparencyV1.configureCustomVisual(root));
    assertEquals(1f, opacity.get().floatValue());
  }

  /** 空输入不得伪报视觉配置已经成功。 */
  @Test
  void nullInputDoesNotClaimTransparencyWasConfigured() {
    assertFalse(StarsectorVisualDialogTransparencyV1.configureInteractionDialog(null));
    assertFalse(StarsectorVisualDialogTransparencyV1.configureCustomVisual(null));
  }

  /** 接口代理只需要补齐 Object 方法和基础返回类型，其他路径不应被测试调用。 */
  private static Object defaultValue(Method method, Object proxy, Object[] arguments) {
    String name = method.getName();
    if ("toString".equals(name)) {
      return "TransparencyFixture";
    }
    if ("hashCode".equals(name)) {
      return Integer.valueOf(System.identityHashCode(proxy));
    }
    if ("equals".equals(name)) {
      return Boolean.valueOf(proxy == arguments[0]);
    }
    Class<?> type = method.getReturnType();
    // 最小替身只处理公开透明路径会触发的返回值；复杂 UI 方法留给真实游戏门禁。
    if (type == boolean.class) {
      return Boolean.FALSE;
    }
    if (type == float.class) {
      return Float.valueOf(0f);
    }
    if (type == double.class) {
      return Double.valueOf(0d);
    }
    if (type == int.class) {
      return Integer.valueOf(0);
    }
    if (type == long.class) {
      return Long.valueOf(0L);
    }
    // 引用返回类型在未调用分支上返回 null，避免为透明测试复制整套游戏 API。
    return null;
  }
}
