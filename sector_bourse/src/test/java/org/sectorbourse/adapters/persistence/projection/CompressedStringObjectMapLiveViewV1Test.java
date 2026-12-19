/*
 * 测试职责：保护 generation domain 的物理压缩与 canonical 透明读取。
 * 失败不变量：root/外部 key 不得压缩，domain entrySet 必须还原原始文本。
 */
package org.sectorbourse.adapters.persistence.projection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.StateStore;

class CompressedStringObjectMapLiveViewV1Test {
  @Test
  void generationDomainCompressesPhysicallyAndReadsBackCanonicalText() {
    Map<String, String> physical = new LinkedHashMap<String, String>();
    CompressedStringObjectMapLiveViewV1 view = new CompressedStringObjectMapLiveViewV1(physical);
    String canonical = "{\"payload\":\"" + repeat('x', 8_000) + "\"}";
    String key = GenerationDomain.MARKET.key(GenerationId.of(1L));

    assertEquals(null, view.put(key, canonical));
    assertTrue(physical.get(key).startsWith(PersistentTextCompressionV1.PREFIX));
    assertTrue(physical.get(key).length() < canonical.length());
    assertEquals(canonical, view.get(key));
    assertEquals(canonical, view.entrySet().iterator().next().getValue());
    assertEquals(canonical, view.remove(key));
  }

  @Test
  void rootAndForeignTextRemainPlain() {
    Map<String, String> physical = new LinkedHashMap<String, String>();
    CompressedStringObjectMapLiveViewV1 view = new CompressedStringObjectMapLiveViewV1(physical);
    String longRoot = "{\"payload\":\"" + repeat('r', 4_000) + "\"}";
    String foreign = "{\"payload\":\"" + repeat('f', 4_000) + "\"}";

    view.put(StateStore.ROOT_KEY, longRoot);
    physical.put("other_mod.state", foreign);

    assertEquals(longRoot, physical.get(StateStore.ROOT_KEY));
    assertEquals(foreign, physical.get("other_mod.state"));
  }

  private static String repeat(char value, int count) {
    StringBuilder result = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
