/*
 * 测试职责：验证 String/Object map 投影严格区分值类型并保留外部键。
 * 边界：不转换对象、不调用 toString、不修改 legacy 或 foreign entry。
 */
package org.sectorbourse.adapters.persistence.projection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 不强制转换类型的严格 String/Object 投影可执行证据。 */
class StringObjectMapProjectionTest {
  /** 保留命名空间前缀。 */
  private static final String PREFIX = "sector_bourse.";

  /** 旧只读 key。 */
  private static final String LEGACY = "legacy_external_state";

  @Test
  void captureClassifiesStringAndUnsupportedValuesWithoutCoercion() {
    Map<String, Object> source = new LinkedHashMap<String, Object>();
    Object unsupported = new Object();
    source.put("sector_bourse.root", "{\"root\":true}");
    source.put("sector_bourse.gen.0000000001.market", "{\"market\":true}");
    source.put("sector_bourse.unknown", unsupported);
    source.put(LEGACY, unsupported);
    source.put("other_mod.state", unsupported);
    source.put(null, "foreign-null-key");

    StringObjectMapProjectionV1 projection =
        StringObjectMapProjectionV1.capture(source, PREFIX, LEGACY);

    assertEquals(
        "sector_bourse.gen.0000000001.market",
        projection.namespaceStringValues().keySet().iterator().next());
    assertEquals(2, projection.namespaceStringValues().size());
    assertEquals(
        Arrays.asList(
            "sector_bourse.gen.0000000001.market", "sector_bourse.root", "sector_bourse.unknown"),
        Arrays.asList(projection.namespaceKeys().toArray(new String[0])));
    assertEquals(
        "java.lang.Object", projection.nonStringNamespaceValueTypes().get("sector_bourse.unknown"));
    assertTrue(projection.hasNonStringNamespaceValue());
    assertTrue(projection.legacyKeyPresent());
    assertEquals("java.lang.Object", projection.legacyValueType().get());
    assertEquals(2, projection.foreignKeyCount());
    assertTrue(projection.mapIdentityHash().matches("[0-9a-f]{8}"));
    assertEquals(source.getClass().getName(), projection.mapClassName());
    assertFalse(projection.namespaceStringValues().containsKey("sector_bourse.unknown"));
  }

  @Test
  void liveViewMutatesOnlyNamespacedStringsAndPreservesLegacyAndForeignKeys() {
    Map<String, Object> source = new LinkedHashMap<String, Object>();
    Object foreign = new Object();
    Object legacy = new Object();
    Object blocked = new Object();
    source.put(LEGACY, legacy);
    source.put("foreign.key", foreign);
    source.put("sector_bourse.blocked", blocked);
    source.put("sector_bourse.writable", "old");
    StringObjectMapLiveViewV1 view = new StringObjectMapLiveViewV1(source, PREFIX, LEGACY);

    assertEquals("old", view.put("sector_bourse.writable", "new"));
    assertEquals("new", source.get("sector_bourse.writable"));
    assertEquals("new", view.get("sector_bourse.writable"));
    assertNull(view.get("sector_bourse.blocked"));
    assertTrue(view.containsKey("sector_bourse.blocked"));
    assertTrue(view.containsKey(LEGACY));
    assertFalse(view.containsKey("foreign.key"));
    assertTrue(source.containsKey(LEGACY));
    assertTrue(source.containsKey("foreign.key"));
    assertEquals(foreign, source.get("foreign.key"));
    assertEquals(legacy, source.get(LEGACY));

    assertThrows(
        IllegalArgumentException.class, () -> view.put("sector_bourse.blocked", "coerced"));
    assertThrows(IllegalArgumentException.class, () -> view.remove("sector_bourse.blocked"));
    assertThrows(UnsupportedOperationException.class, () -> view.put("foreign.key", "changed"));
    assertThrows(UnsupportedOperationException.class, () -> view.put(LEGACY, "changed"));
    assertThrows(UnsupportedOperationException.class, () -> view.remove(LEGACY));
    assertEquals(blocked, source.get("sector_bourse.blocked"));
    assertEquals(foreign, source.get("foreign.key"));
    assertEquals(legacy, source.get(LEGACY));

    assertEquals("new", view.remove("sector_bourse.writable"));
    assertFalse(source.containsKey("sector_bourse.writable"));
  }

  @Test
  void emptyAndLegacyFreeMapsRemainDistinctFromNonStringBlocks() {
    Map<String, Object> source = new LinkedHashMap<String, Object>();
    source.put("sector_bourse.root", "value");

    StringObjectMapProjectionV1 projection =
        StringObjectMapProjectionV1.capture(source, PREFIX, LEGACY);

    assertFalse(projection.hasNonStringNamespaceValue());
    assertFalse(projection.legacyKeyPresent());
    assertFalse(projection.legacyValueType().isPresent());
    assertEquals(0, projection.foreignKeyCount());
  }
}
