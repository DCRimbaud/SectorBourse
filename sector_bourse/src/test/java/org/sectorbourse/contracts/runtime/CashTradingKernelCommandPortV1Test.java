// 用反射守卫现金交易内核命令端口的窄接口形状。
// 不变量：端口恰好只有 preview、submit、cancel 三个方法，签名与返回类型固定，且不实现任何接口。
// 出现多余方法或签名漂移即失败，防止端口被悄悄扩宽破坏窄契约。

package org.sectorbourse.contracts.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;

/** 针对窄现金交易端口的可执行守卫。 */
class CashTradingKernelCommandPortV1Test {
  @Test
  void exposesOnlyTheThreeExistingOrderCommands() {
    Method[] methods = CashTradingKernelCommandPortV1.class.getDeclaredMethods();
    assertEquals(3, methods.length);

    Method preview = method(methods, "preview");
    Method submit = method(methods, "submit");
    Method cancel = method(methods, "cancel");
    assertEquals(OrderPreviewV1.class, preview.getReturnType());
    assertEquals(OrderResultV1.class, submit.getReturnType());
    assertEquals(OrderResultV1.class, cancel.getReturnType());
    assertEquals(
        Arrays.asList(OrderSubmissionCommandV1.class), Arrays.asList(preview.getParameterTypes()));
    assertEquals(
        Arrays.asList(OrderSubmissionCommandV1.class), Arrays.asList(submit.getParameterTypes()));
    assertEquals(
        Arrays.asList(OrderCancelCommandV1.class), Arrays.asList(cancel.getParameterTypes()));
    assertTrue(
        !Arrays.stream(CashTradingKernelCommandPortV1.class.getInterfaces()).findAny().isPresent());
  }

  private static Method method(Method[] methods, String name) {
    List<Method> matches = Arrays.asList(methods);
    for (Method method : matches) {
      if (method.getName().equals(name)) {
        return method;
      }
    }
    throw new AssertionError("missing method: " + name);
  }
}
