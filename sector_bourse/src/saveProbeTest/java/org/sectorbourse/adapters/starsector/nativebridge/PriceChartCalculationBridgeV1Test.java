/*
 * 测试职责：验证 ABI135/136 原生桥常量、方法签名以及桥类初始化时完成两条图表端口绑定。
 * 边界：只做类加载与反射检查，不加载 DLL、不调用原生函数、不启动游戏或读取存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class PriceChartCalculationBridgeV1Test {
  @Test
  void exposesAbi135And136AndBindsBothStatelessChartTransportsOnClassInitialization()
      throws Exception {
    assertEquals(135, SectorBourseNativeBridge.LIVE_OPERATION_CALCULATE_PRICE_CHART);
    assertEquals(136, SectorBourseNativeBridge.LIVE_OPERATION_CALCULATE_PRICE_CHART_PROJECTION);
    Method method = SectorBourseNativeBridge.class.getMethod("calculatePriceChart", String.class);
    assertTrue(Modifier.isPublic(method.getModifiers()));
    assertTrue(Modifier.isStatic(method.getModifiers()));
    assertEquals(String.class, method.getReturnType());
    Method projectionMethod =
        SectorBourseNativeBridge.class.getMethod("calculatePriceChartProjection", String.class);
    assertTrue(Modifier.isPublic(projectionMethod.getModifiers()));
    assertTrue(Modifier.isStatic(projectionMethod.getModifiers()));
    assertEquals(String.class, projectionMethod.getReturnType());

    Class.forName(
        SectorBourseNativeBridge.class.getName(),
        true,
        SectorBourseNativeBridge.class.getClassLoader());
    Class<?> transport =
        Class.forName(
            "org.sectorbourse.ui.PriceChartCalculationTransportV1",
            true,
            SectorBourseNativeBridge.class.getClassLoader());
    Method requiredCall = transport.getDeclaredMethod("requiredCall");
    requiredCall.setAccessible(true);
    Object call = requiredCall.invoke(null);
    assertNotNull(call);
    assertTrue(call instanceof UnaryOperator);

    Class<?> projectionTransport =
        Class.forName(
            "org.sectorbourse.ui.PriceChartProjectionTransportV1",
            true,
            SectorBourseNativeBridge.class.getClassLoader());
    Method projectionRequiredCall = projectionTransport.getDeclaredMethod("requiredCall");
    projectionRequiredCall.setAccessible(true);
    Object projectionCall = projectionRequiredCall.invoke(null);
    assertNotNull(projectionCall);
    assertTrue(projectionCall instanceof UnaryOperator);
  }
}
