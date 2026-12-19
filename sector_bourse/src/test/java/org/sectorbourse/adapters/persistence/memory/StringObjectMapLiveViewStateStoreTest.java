/*
 * 测试职责：验证现有 StateStore 经混合 String/Object 游戏 map 视图读写。
 * 边界：外部键和旧键保持只读，非 String SXB 值不得被转换或覆盖。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.projection.StringObjectMapLiveViewV1;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.SaveAttemptPhase;
import org.sectorbourse.contracts.persistence.StateStore;

/** 证明现有 StateStore 可经混合 String/Object 游戏 map 视图工作。 */
class StringObjectMapLiveViewStateStoreTest {
  @Test
  void canonicalSaveAndStableReadbackPreserveLegacyAndForeignKeys() {
    Map<String, Object> persistentData = new LinkedHashMap<String, Object>();
    Object foreign = new Object();
    persistentData.put("other_mod.runtimeObject", foreign);
    StringObjectMapLiveViewV1 view =
        new StringObjectMapLiveViewV1(
            persistentData, "sector_bourse.", StateStore.LEGACY_STATE_KEY);
    InMemoryStateStore store = new InMemoryStateStore(view);

    assertEquals(
        SaveAttemptPhase.CONFIRMED,
        store
            .save(
                StateStoreTestFixtures.request(
                    "persistent-data-one", StateStoreTestFixtures.standardParts("one"), null))
            .phase());
    persistentData.put(StateStore.LEGACY_STATE_KEY, "{\"legacy\":true}");
    assertEquals(LoadStatus.ACTIVE, store.load().status());
    assertEquals(
        SaveAttemptPhase.CONFIRMED,
        store
            .save(
                StateStoreTestFixtures.request(
                    "persistent-data-two", StateStoreTestFixtures.standardParts("two"), null))
            .phase());

    assertEquals(LoadStatus.ACTIVE, store.load().status());
    assertEquals("{\"legacy\":true}", persistentData.get(StateStore.LEGACY_STATE_KEY));
    assertSame(foreign, persistentData.get("other_mod.runtimeObject"));
    for (Map.Entry<String, Object> entry : persistentData.entrySet()) {
      if (entry.getKey() != null && entry.getKey().startsWith("sector_bourse.")) {
        assertTrue(entry.getValue() instanceof String);
      }
    }
  }
}
