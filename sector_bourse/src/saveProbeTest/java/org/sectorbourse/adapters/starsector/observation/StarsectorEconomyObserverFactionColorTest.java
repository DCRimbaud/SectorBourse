/*
 * 测试职责：验证观察层通过真实 FactionAPI.getBaseUIColor() 捕获原始 ARGB，并只把颜色写入内存快照。
 * 失败诊断：若失败，先核对 API 代理的方法签名、ARGB 保留和快照映射防御性复制。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fs.starfarer.api.campaign.FactionAPI;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;

class StarsectorEconomyObserverFactionColorTest {
  @Test
  void capturesBaseUiColorFromFactionApi() {
    FactionAPI faction = faction("hegemony", new Color(0x45, 0xa1, 0xd2, 0x80), false);

    assertEquals(
        Integer.valueOf(0x8045a1d2), StarsectorEconomyObserver.captureFactionColor(faction));
  }

  @Test
  void captureFailureFallsBackToNoColorWithoutThrowing() {
    FactionAPI failing =
        (FactionAPI)
            Proxy.newProxyInstance(
                FactionAPI.class.getClassLoader(),
                new Class<?>[] {FactionAPI.class},
                (proxy, method, args) -> {
                  if ("getBaseUIColor".equals(method.getName())) {
                    throw new IllegalStateException("broken third-party faction");
                  }
                  if ("getId".equals(method.getName())) {
                    return "broken";
                  }
                  if ("toString".equals(method.getName())) {
                    return "broken-faction";
                  }
                  if ("hashCode".equals(method.getName())) {
                    return Integer.valueOf(System.identityHashCode(proxy));
                  }
                  if ("equals".equals(method.getName())) {
                    return Boolean.valueOf(proxy == args[0]);
                  }
                  return null;
                });

    assertNull(StarsectorEconomyObserver.captureFactionColor(failing));
  }

  @Test
  void snapshotCopiesRuntimeFactionColorsIntoReadOnlyMap() {
    Map<String, Integer> source = new HashMap<String, Integer>();
    source.put("hegemony", Integer.valueOf(0xff45a1d2));
    GameEconomySnapshot snapshot =
        new GameEconomySnapshot(
            new GameRuntimeIdentity(
                "0.98", "206-01-01", "player", "Player", "seed", "normal", false),
            1,
            0,
            0,
            0,
            0,
            0,
            0,
            Collections.<String>emptyList(),
            0,
            0,
            0,
            Collections.<String>emptyList(),
            Collections.<GameMarketObservation>emptyList(),
            EconomySectorClassificationBatchV1.fromAuthoritativeFields(
                Collections
                    .<org.sectorbourse.contracts.economy.EconomySectorClassificationV1>emptyList(),
                "0000000000000000000000000000000000000000000000000000000000000000",
                "0000000000000000000000000000000000000000000000000000000000000000"),
            source);
    source.put("later", Integer.valueOf(0xff000000));

    assertEquals(
        Collections.singletonMap("hegemony", Integer.valueOf(0xff45a1d2)),
        snapshot.factionColorsById());
  }

  private static FactionAPI faction(String id, Color color, boolean player) {
    return (FactionAPI)
        Proxy.newProxyInstance(
            FactionAPI.class.getClassLoader(),
            new Class<?>[] {FactionAPI.class},
            (proxy, method, args) -> {
              if ("getId".equals(method.getName())) {
                return id;
              }
              if ("getBaseUIColor".equals(method.getName())) {
                return color;
              }
              if ("isPlayerFaction".equals(method.getName())) {
                return Boolean.valueOf(player);
              }
              if ("toString".equals(method.getName())) {
                return id;
              }
              if ("hashCode".equals(method.getName())) {
                return Integer.valueOf(System.identityHashCode(proxy));
              }
              if ("equals".equals(method.getName())) {
                return Boolean.valueOf(proxy == args[0]);
              }
              return null;
            });
  }
}
