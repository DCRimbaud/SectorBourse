/*
 * 职责：离线锁定战役会话的类级归属，确保插件不保留静态可变会话且每份 session 状态独立。
 * 边界：只检查已编译类和纯内存对象，不初始化插件、不访问 Global、正式存档或原生 DLL。
 */
package org.sectorbourse.adapters.starsector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;

class CampaignSessionOwnerTest {
  @Test
  void pluginHasNoStaticMutableCampaignState() throws Exception {
    Class<?> plugin =
        Class.forName(
            "org.sectorbourse.adapters.starsector.SectorBourseModPlugin",
            false,
            CampaignSessionOwnerTest.class.getClassLoader());
    Field activeSession = null;
    for (Field field : plugin.getDeclaredFields()) {
      if (Modifier.isStatic(field.getModifiers())) {
        assertTrue(
            Modifier.isFinal(field.getModifiers()),
            "Static field must be immutable: " + field.getName());
      } else if ("activeSession".equals(field.getName())) {
        activeSession = field;
      }
    }
    assertNotNull(activeSession);
    assertEquals(
        "org.sectorbourse.adapters.starsector.StarsectorCampaignSessionV1",
        activeSession.getType().getName());

    Class<?> session =
        Class.forName(
            "org.sectorbourse.adapters.starsector.StarsectorCampaignSessionV1",
            false,
            CampaignSessionOwnerTest.class.getClassLoader());
    for (Field field : session.getDeclaredFields()) {
      assertFalse(
          Modifier.isStatic(field.getModifiers()),
          "Campaign session field must be per-instance: " + field.getName());
    }
  }

  @Test
  void sessionsKeepIndependentIdsAndClosedState() {
    StarsectorCampaignSessionV1 first = new StarsectorCampaignSessionV1(sectorProxy());
    StarsectorCampaignSessionV1 second = new StarsectorCampaignSessionV1(sectorProxy());

    assertNotEquals(first.campaignSessionId, second.campaignSessionId);
    assertNotEquals(first.diagnostics, second.diagnostics);
    assertTrue(first.diagnostics.reserveUiLogWriteChars(1L, 1L));
    assertFalse(first.diagnostics.reserveUiLogWriteChars(1L, 1L));
    assertTrue(second.diagnostics.reserveUiLogWriteChars(1L, 1L));
    assertFalse(first.closed);
    assertFalse(second.closed);
    first.closed = true;
    assertTrue(first.closed);
    assertFalse(second.closed);
    first.diagnostics.close();
    assertTrue(first.diagnostics.isClosed());
    assertFalse(second.diagnostics.isClosed());
    assertFalse(first.diagnostics.reserveUiLogWriteChars(1L, 2L));
    assertTrue(second.diagnostics.reserveUiLogWriteChars(1L, 2L));
  }

  private static SectorAPI sectorProxy() {
    return (SectorAPI)
        Proxy.newProxyInstance(
            SectorAPI.class.getClassLoader(),
            new Class<?>[] {SectorAPI.class},
            (proxy, method, arguments) -> {
              if ("toString".equals(method.getName())) {
                return "fake-sector";
              }
              if ("hashCode".equals(method.getName())) {
                return Integer.valueOf(System.identityHashCode(proxy));
              }
              if ("equals".equals(method.getName())) {
                return Boolean.valueOf(proxy == arguments[0]);
              }
              throw new UnsupportedOperationException(method.getName());
            });
  }
}
