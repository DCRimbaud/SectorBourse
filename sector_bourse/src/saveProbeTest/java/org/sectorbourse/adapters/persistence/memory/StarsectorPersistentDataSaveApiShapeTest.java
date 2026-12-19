/*
 * 测试职责：以 Java 17 动态 SectorAPI 形状探针执行生产 Starsector StateStore 适配器。
 * 边界：只在丢弃式 Object map 上验证 API 形状、六域 root-last 和重新绑定读回，不读取游戏存档。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.persistence.StarsectorPersistentDataStateStore;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.SaveAttemptPhase;
import org.sectorbourse.contracts.persistence.StateStore;

/** 真实 Adapter 类对 Starsector `getPersistentData()` 形状的隔离执行证据。 */
class StarsectorPersistentDataSaveApiShapeTest {
  @Test
  void sixDomainsPublishBeforeRootAndReloadThroughASecondApiBinding() {
    Map<String, Object> persistentData = new LinkedHashMap<String, Object>();
    Attachment foreignValue = new Attachment("foreign");
    persistentData.put("other_mod.object", foreignValue);
    SectorAPI sector = sectorWithPersistentData(persistentData);
    StarsectorPersistentDataStateStore store = new StarsectorPersistentDataStateStore(sector);
    EnumMap<GenerationDomain, String> parts =
        StateStoreTestFixtures.standardParts("save-api-shape");

    assertEquals(
        SaveAttemptPhase.CONFIRMED,
        store.save(StateStoreTestFixtures.request("save-api-attempt", parts, null)).phase());

    GenerationId generationId = GenerationId.of(1L);
    List<String> expectedWrites = new ArrayList<String>();
    for (GenerationDomain domain : GenerationDomain.values()) {
      String key = domain.key(generationId);
      expectedWrites.add(key);
      assertEquals(parts.get(domain), persistentData.get(key));
    }
    expectedWrites.add(StateStore.ROOT_KEY);
    assertEquals(
        expectedWrites,
        new ArrayList<String>(persistentData.keySet())
            .subList(persistentData.size() - expectedWrites.size(), persistentData.size()));
    assertEquals(StateStore.ROOT_KEY, expectedWrites.get(expectedWrites.size() - 1));
    assertSame(foreignValue, persistentData.get("other_mod.object"));

    StarsectorPersistentDataStateStore rebound =
        new StarsectorPersistentDataStateStore(sectorWithPersistentData(persistentData));
    LoadOutcome loaded = rebound.load();

    assertEquals(LoadStatus.ACTIVE, loaded.status());
    assertEquals(parts, loaded.selectedPartTexts());
    assertTrue(rebound.diagnostics().mapIdentityStable());
  }

  private static SectorAPI sectorWithPersistentData(Map<String, Object> persistentData) {
    return (SectorAPI)
        Proxy.newProxyInstance(
            SectorAPI.class.getClassLoader(),
            new Class<?>[] {SectorAPI.class},
            (proxy, method, args) -> {
              if ("getPersistentData".equals(method.getName())) {
                return persistentData;
              }
              if ("toString".equals(method.getName())) {
                return "SaveApiShapeSector";
              }
              if ("hashCode".equals(method.getName())) {
                return System.identityHashCode(proxy);
              }
              if ("equals".equals(method.getName())) {
                return proxy == args[0];
              }
              throw new UnsupportedOperationException(method.getName());
            });
  }

  private static final class Attachment {
    private final String value;

    private Attachment(String value) {
      this.value = value;
    }

    @Override
    public String toString() {
      return value;
    }
  }
}
