/*
 * 测试职责：验证股票主键迁移映射的顺序、解析和冲突拒绝。
 * 失败不变量：自映射、重复目标、主键链和空值不得进入可执行迁移映射。
 */
package org.sectorbourse.contracts.company;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CompanyCatalogInstrumentMigrationMapV1Test {
  @Test
  void explicitMapResolvesInStableOrder() {
    Map<String, String> source = new LinkedHashMap<String, String>();
    source.put("eq.z-legacy", "eq.a-target");
    source.put("eq.a-legacy", "eq.z-target");

    CompanyCatalogInstrumentMigrationMapV1 mapping =
        CompanyCatalogInstrumentMigrationMapV1.of(source);

    assertEquals(2, mapping.size());
    assertEquals(
        java.util.Arrays.asList("eq.a-legacy", "eq.z-legacy"),
        new java.util.ArrayList<String>(mapping.mappings().keySet()));
    assertEquals("eq.z-target", mapping.resolve("eq.a-legacy").get());
    assertFalse(mapping.resolve("eq.missing").isPresent());
  }

  @Test
  void rejectsSelfDuplicateTargetAndMigrationChains() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompanyCatalogInstrumentMigrationMapV1.of(
                java.util.Collections.singletonMap("eq.a", "eq.a")));
    Map<String, String> duplicateTarget = new LinkedHashMap<String, String>();
    duplicateTarget.put("eq.a", "eq.target");
    duplicateTarget.put("eq.b", "eq.target");
    assertThrows(
        IllegalArgumentException.class,
        () -> CompanyCatalogInstrumentMigrationMapV1.of(duplicateTarget));
    Map<String, String> chain = new LinkedHashMap<String, String>();
    chain.put("eq.a", "eq.b");
    chain.put("eq.b", "eq.c");
    assertThrows(
        IllegalArgumentException.class, () -> CompanyCatalogInstrumentMigrationMapV1.of(chain));
  }
}
