/*
 * 测试职责：锁定自选偏好完整往返，防止视口行预算再次演变为业务集合静默截断。
 * 边界：只验证纯编码和持久化路径源码契约，不加载 Campaign 或修改游戏内存。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TradingTerminalWatchlistPreferenceTest {
  @Test
  void preferenceRoundTripsMoreThanOneHundredEntriesWithoutTruncation() {
    Set<String> expected = new LinkedHashSet<String>();
    for (int index = 0; index < 150; index++) {
      expected.add(String.format(java.util.Locale.ROOT, "equity:watch-%03d", index));
    }

    String encoded = TradingTerminalSessionController.encodeWatchlistPreference(expected);
    Set<String> decoded = TradingTerminalSessionController.decodeWatchlistPreference(encoded);

    assertEquals(expected, decoded);
    assertEquals(150, decoded.size());
  }

  @Test
  void marketLookupAndPersistenceDoNotApplyViewportRowLimitToBusinessSet() throws Exception {
    StringBuilder sourceBuilder = new StringBuilder();
    for (String file :
        new String[] {
          "TradingTerminalSessionController.java",
          "TradingTerminalSessionInputV1.java",
          "TradingTerminalSessionPresenterV1.java",
          "TradingTerminalSessionStateV1.java"
        }) {
      sourceBuilder.append(
          new String(
              Files.readAllBytes(
                  Paths.get(
                      "src",
                      "starsectorAdapter",
                      "java",
                      "org",
                      "sectorbourse",
                      "adapters",
                      "starsector",
                      "ui",
                      file)),
              StandardCharsets.UTF_8));
    }
    String source = sourceBuilder.toString();

    assertTrue(source.contains("return sortedMarketIdsForActiveFilter(snapshot);"));
    assertTrue(source.contains("decodeWatchlistPreference(raw)"));
    assertFalse(source.contains("watchlistInstrumentIds.size() < MAX_RENDERED_WATCHLIST_ROWS"));
    assertFalse(
        source.contains(
            "limited(sortedMarketIdsForActiveFilter(snapshot), MAX_RENDERED_WATCHLIST_ROWS)"));
  }
}
