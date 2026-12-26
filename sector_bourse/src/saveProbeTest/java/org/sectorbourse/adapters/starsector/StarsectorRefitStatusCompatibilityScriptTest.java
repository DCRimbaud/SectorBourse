/*
 * 测试职责：验证自用装配状态槽修复只在槽位数不一致时重建，并在匹配或非舰船对象上保持无操作。
 */
package org.sectorbourse.adapters.starsector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class StarsectorRefitStatusCompatibilityScriptTest {
  @Test
  void repairsOnlyWhenModuleStatusCountDiffersFromVariantSlots() {
    AtomicInteger statusCount = new AtomicInteger(1);
    AtomicInteger repairs = new AtomicInteger();
    FleetMemberAPI mismatched = member(false, 2, statusCount, repairs);

    assertTrue(StarsectorRefitStatusCompatibilityScript.repairIfNeeded(mismatched));
    assertEquals(1, repairs.get());
    assertEquals(3, statusCount.get());

    assertFalse(StarsectorRefitStatusCompatibilityScript.repairIfNeeded(mismatched));
    assertEquals(1, repairs.get());
  }

  @Test
  void skipsFighterWingsAndMissingVariants() {
    AtomicInteger repairs = new AtomicInteger();
    FleetMemberAPI fighter = member(true, 2, new AtomicInteger(1), repairs);
    FleetMemberAPI missingVariant = member(false, 0, new AtomicInteger(1), repairs, true);

    assertFalse(StarsectorRefitStatusCompatibilityScript.repairIfNeeded(null));
    assertFalse(StarsectorRefitStatusCompatibilityScript.repairIfNeeded(fighter));
    assertFalse(StarsectorRefitStatusCompatibilityScript.repairIfNeeded(missingVariant));
    assertEquals(0, repairs.get());
  }

  private static FleetMemberAPI member(
      boolean fighter, int moduleSlots, AtomicInteger statusCount, AtomicInteger repairs) {
    return member(fighter, moduleSlots, statusCount, repairs, false);
  }

  private static FleetMemberAPI member(
      boolean fighter,
      int moduleSlots,
      AtomicInteger statusCount,
      AtomicInteger repairs,
      boolean missingVariant) {
    ShipVariantAPI variant =
        (ShipVariantAPI)
            Proxy.newProxyInstance(
                ShipVariantAPI.class.getClassLoader(),
                new Class<?>[] {ShipVariantAPI.class},
                (proxy, method, args) -> {
                  if ("getModuleSlots".equals(method.getName())) {
                    return Collections.nCopies(moduleSlots, "slot");
                  }
                  return defaultValue(method.getReturnType());
                });
    FleetMemberStatusAPI status =
        (FleetMemberStatusAPI)
            Proxy.newProxyInstance(
                FleetMemberStatusAPI.class.getClassLoader(),
                new Class<?>[] {FleetMemberStatusAPI.class},
                (proxy, method, args) -> {
                  if ("getNumStatuses".equals(method.getName())) {
                    return statusCount.get();
                  }
                  if ("updateNumStatusesFromMember".equals(method.getName())) {
                    repairs.incrementAndGet();
                    statusCount.set(1 + moduleSlots);
                    return null;
                  }
                  return defaultValue(method.getReturnType());
                });
    return (FleetMemberAPI)
        Proxy.newProxyInstance(
            FleetMemberAPI.class.getClassLoader(),
            new Class<?>[] {FleetMemberAPI.class},
            (proxy, method, args) -> {
              if ("isFighterWing".equals(method.getName())) {
                return fighter;
              }
              if ("getVariant".equals(method.getName())) {
                return missingVariant ? null : variant;
              }
              if ("getStatus".equals(method.getName())) {
                return status;
              }
              return defaultValue(method.getReturnType());
            });
  }

  private static Object defaultValue(Class<?> type) {
    if (!type.isPrimitive()) {
      return null;
    }
    if (type == boolean.class) {
      return false;
    }
    if (type == char.class) {
      return Character.valueOf('\0');
    }
    if (type == byte.class) {
      return Byte.valueOf((byte) 0);
    }
    if (type == short.class) {
      return Short.valueOf((short) 0);
    }
    if (type == int.class) {
      return Integer.valueOf(0);
    }
    if (type == long.class) {
      return Long.valueOf(0L);
    }
    if (type == float.class) {
      return Float.valueOf(0f);
    }
    if (type == double.class) {
      return Double.valueOf(0d);
    }
    return null;
  }
}
