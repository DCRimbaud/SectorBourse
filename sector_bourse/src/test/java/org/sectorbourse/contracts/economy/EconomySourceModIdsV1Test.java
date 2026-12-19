// 锁定来源模组标识规范化契约：过滤未知与空白输入，去重并按确定性顺序排序。
// 原版或无归属输入必须产出空集合且与空输入等价，防止来源归因被伪造。

package org.sectorbourse.contracts.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;

/** 确定性的 source-mod 标识符规范化测试。 */
class EconomySourceModIdsV1Test {
  @Test
  void filtersUnknownAndSortsDistinctIdentifiers() {
    EconomySourceModIdsV1 ids =
        EconomySourceModIdsV1.of(
            Arrays.asList(
                " AlphaMod ", "BetaMod", " unknown ", "UNKNOWN", "", null, "BetaMod", "alphamod"));

    assertEquals(Arrays.asList("AlphaMod", "BetaMod", "alphamod"), ids.values());
    assertEquals(3, ids.count());
  }

  @Test
  void vanillaOrUnattributedInputProducesEmptySet() {
    EconomySourceModIdsV1 ids =
        EconomySourceModIdsV1.of(Arrays.asList(null, "", "unknown", "UNKNOWN"));

    assertTrue(ids.values().isEmpty());
    assertEquals(0, ids.count());
    assertEquals(EconomySourceModIdsV1.of(Collections.<String>emptyList()), ids);
  }
}
