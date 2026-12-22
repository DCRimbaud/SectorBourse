/*
 * 测试职责：验证 ABI137 原生桥常量、方法签名以及桥类初始化后的 bootstrap 传输绑定。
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

class ParticipantMarketBootstrapBridgeV1Test {
  @Test
  void exposesAbi137AndBindsStatelessBootstrapTransportOnClassInitialization() throws Exception {
    assertEquals(137, SectorBourseNativeBridge.LIVE_OPERATION_BOOTSTRAP_PARTICIPANT_MARKET_DAY);
    Method method =
        SectorBourseNativeBridge.class.getMethod("bootstrapParticipantMarketDay", String.class);
    assertTrue(Modifier.isPublic(method.getModifiers()));
    assertTrue(Modifier.isStatic(method.getModifiers()));
    assertEquals(String.class, method.getReturnType());

    Class.forName(
        SectorBourseNativeBridge.class.getName(),
        true,
        SectorBourseNativeBridge.class.getClassLoader());
    Class<?> transport =
        Class.forName(
            "org.sectorbourse.modules.participant.ParticipantMarketBootstrapTransportV1",
            true,
            SectorBourseNativeBridge.class.getClassLoader());
    Method requiredCall = transport.getDeclaredMethod("requiredCall");
    requiredCall.setAccessible(true);
    Object call = requiredCall.invoke(null);
    assertNotNull(call);
    assertTrue(call instanceof UnaryOperator);
  }

  @Test
  void exposesContextualLiveTransportOverloadsWithoutLoadingNativeLibrary() throws Exception {
    assertContextualBridge("snapshotLiveCashStock", long.class, String.class);
    assertContextualBridge("closeLiveCashStock", long.class, String.class);
    assertContextualBridge("exportCommittedSnapshotLiveCashStock", long.class, String.class);
    assertContextualBridge("restoreCommittedSnapshotLiveCashStock", long.class, String.class);
  }

  private static void assertContextualBridge(String name, Class<?>... parameters) throws Exception {
    Method method = SectorBourseNativeBridge.class.getMethod(name, parameters);
    assertTrue(Modifier.isPublic(method.getModifiers()));
    assertTrue(Modifier.isStatic(method.getModifiers()));
    assertEquals(String.class, method.getReturnType());
  }
}
